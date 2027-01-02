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

package org.apache.cloudstack.veeam.adapter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import javax.inject.Inject;

import org.apache.cloudstack.acl.SecurityChecker;
import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiServerService;
import org.apache.cloudstack.api.BaseAsyncCmd;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.command.admin.backup.CreateImageTransferCmd;
import org.apache.cloudstack.api.command.admin.backup.DeleteVmCheckpointCmd;
import org.apache.cloudstack.api.command.admin.backup.FinalizeBackupCmd;
import org.apache.cloudstack.api.command.admin.backup.FinalizeImageTransferCmd;
import org.apache.cloudstack.api.command.admin.backup.ListImageTransfersCmd;
import org.apache.cloudstack.api.command.admin.backup.ListVmCheckpointsCmd;
import org.apache.cloudstack.api.command.admin.backup.StartBackupCmd;
import org.apache.cloudstack.api.command.admin.cluster.ListClustersCmd;
import org.apache.cloudstack.api.command.admin.host.ListHostsCmd;
import org.apache.cloudstack.api.command.admin.storage.ListStoragePoolsCmd;
import org.apache.cloudstack.api.command.admin.vm.AssignVMCmd;
import org.apache.cloudstack.api.command.admin.vm.DeployVMCmdByAdmin;
import org.apache.cloudstack.api.command.admin.vm.DestroyVMCmdByAdmin;
import org.apache.cloudstack.api.command.admin.volume.DestroyVolumeCmdByAdmin;
import org.apache.cloudstack.api.command.user.backup.ListBackupsCmd;
import org.apache.cloudstack.api.command.user.job.ListAsyncJobsCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworksCmd;
import org.apache.cloudstack.api.command.user.offering.ListServiceOfferingsCmd;
import org.apache.cloudstack.api.command.user.tag.CreateTagsCmd;
import org.apache.cloudstack.api.command.user.tag.ListTagsCmd;
import org.apache.cloudstack.api.command.user.vm.AddNicToVMCmd;
import org.apache.cloudstack.api.command.user.vm.DeployVMCmd;
import org.apache.cloudstack.api.command.user.vm.DestroyVMCmd;
import org.apache.cloudstack.api.command.user.vm.ListNicsCmd;
import org.apache.cloudstack.api.command.user.vm.ListVMsCmd;
import org.apache.cloudstack.api.command.user.vm.RemoveNicFromVMCmd;
import org.apache.cloudstack.api.command.user.vm.StartVMCmd;
import org.apache.cloudstack.api.command.user.vm.StopVMCmd;
import org.apache.cloudstack.api.command.user.vm.UpdateVMCmd;
import org.apache.cloudstack.api.command.user.vmsnapshot.CreateVMSnapshotCmd;
import org.apache.cloudstack.api.command.user.vmsnapshot.DeleteVMSnapshotCmd;
import org.apache.cloudstack.api.command.user.vmsnapshot.ListVMSnapshotCmd;
import org.apache.cloudstack.api.command.user.vmsnapshot.RevertToVMSnapshotCmd;
import org.apache.cloudstack.api.command.user.volume.AssignVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.AttachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.CreateVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DestroyVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DetachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.ListVolumesCmd;
import org.apache.cloudstack.api.command.user.volume.UpdateVolumeCmd;
import org.apache.cloudstack.api.command.user.zone.ListZonesCmd;
import org.apache.cloudstack.api.response.ExceptionResponse;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.api.response.ServiceOfferingResponse;
import org.apache.cloudstack.backup.BackupVO;
import org.apache.cloudstack.backup.ImageTransfer.Direction;
import org.apache.cloudstack.backup.ImageTransfer.Format;
import org.apache.cloudstack.backup.ImageTransferVO;
import org.apache.cloudstack.backup.KVMBackupExportService;
import org.apache.cloudstack.backup.dao.BackupDao;
import org.apache.cloudstack.backup.dao.ImageTransferDao;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobDao;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.query.QueryService;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.sharedfs.SharedFS;
import org.apache.cloudstack.storage.sharedfs.SharedFSService;
import org.apache.cloudstack.veeam.VeeamControlService;
import org.apache.cloudstack.veeam.api.converter.AsyncJobJoinVOToJobConverter;
import org.apache.cloudstack.veeam.api.converter.BackupVOToBackupConverter;
import org.apache.cloudstack.veeam.api.converter.ClusterVOToClusterConverter;
import org.apache.cloudstack.veeam.api.converter.DataCenterJoinVOToDataCenterConverter;
import org.apache.cloudstack.veeam.api.converter.HostJoinVOToHostConverter;
import org.apache.cloudstack.veeam.api.converter.ImageTransferVOToImageTransferConverter;
import org.apache.cloudstack.veeam.api.converter.NetworkVOToNetworkConverter;
import org.apache.cloudstack.veeam.api.converter.NetworkVOToVnicProfileConverter;
import org.apache.cloudstack.veeam.api.converter.NicVOToNicConverter;
import org.apache.cloudstack.veeam.api.converter.ResourceTagVOToTagConverter;
import org.apache.cloudstack.veeam.api.converter.StoreVOToStorageDomainConverter;
import org.apache.cloudstack.veeam.api.converter.UserVmJoinVOToVmConverter;
import org.apache.cloudstack.veeam.api.converter.UserVmVOToCheckpointConverter;
import org.apache.cloudstack.veeam.api.converter.VmSnapshotVOToSnapshotConverter;
import org.apache.cloudstack.veeam.api.converter.VolumeJoinVOToDiskConverter;
import org.apache.cloudstack.veeam.api.dto.Backup;
import org.apache.cloudstack.veeam.api.dto.BaseDto;
import org.apache.cloudstack.veeam.api.dto.Checkpoint;
import org.apache.cloudstack.veeam.api.dto.Cluster;
import org.apache.cloudstack.veeam.api.dto.DataCenter;
import org.apache.cloudstack.veeam.api.dto.Disk;
import org.apache.cloudstack.veeam.api.dto.DiskAttachment;
import org.apache.cloudstack.veeam.api.dto.Host;
import org.apache.cloudstack.veeam.api.dto.ImageTransfer;
import org.apache.cloudstack.veeam.api.dto.Job;
import org.apache.cloudstack.veeam.api.dto.Network;
import org.apache.cloudstack.veeam.api.dto.Nic;
import org.apache.cloudstack.veeam.api.dto.OvfXmlUtil;
import org.apache.cloudstack.veeam.api.dto.ResourceAction;
import org.apache.cloudstack.veeam.api.dto.Snapshot;
import org.apache.cloudstack.veeam.api.dto.Statistic;
import org.apache.cloudstack.veeam.api.dto.StorageDomain;
import org.apache.cloudstack.veeam.api.dto.Tag;
import org.apache.cloudstack.veeam.api.dto.Vm;
import org.apache.cloudstack.veeam.api.dto.VmAction;
import org.apache.cloudstack.veeam.api.dto.VnicProfile;
import org.apache.cloudstack.veeam.utils.CloudConfigUtil;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;

import com.cloud.api.ApiSerializerHelper;
import com.cloud.api.query.dao.AsyncJobJoinDao;
import com.cloud.api.query.dao.DataCenterJoinDao;
import com.cloud.api.query.dao.HostJoinDao;
import com.cloud.api.query.dao.StoragePoolJoinDao;
import com.cloud.api.query.dao.UserVmJoinDao;
import com.cloud.api.query.dao.VolumeJoinDao;
import com.cloud.api.query.vo.AsyncJobJoinVO;
import com.cloud.api.query.vo.DataCenterJoinVO;
import com.cloud.api.query.vo.HostJoinVO;
import com.cloud.api.query.vo.StoragePoolJoinVO;
import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.api.query.vo.VolumeJoinVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.domain.Domain;
import com.cloud.domain.dao.DomainDao;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.HostStats;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.network.NetworkModel;
import com.cloud.network.Networks;
import com.cloud.network.as.AutoScaleVmGroupVmMapVO;
import com.cloud.network.as.dao.AutoScaleVmGroupVmMapDao;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.security.SecurityGroupVMMapVO;
import com.cloud.network.security.SecurityGroupVO;
import com.cloud.network.security.dao.SecurityGroupDao;
import com.cloud.network.security.dao.SecurityGroupVMMapDao;
import com.cloud.offering.ServiceOffering;
import com.cloud.org.Grouping;
import com.cloud.projects.Project;
import com.cloud.projects.ProjectManager;
import com.cloud.server.ResourceTag;
import com.cloud.server.StatsCollector;
import com.cloud.server.TaggedResourceService;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.GuestOS;
import com.cloud.storage.Storage;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeApiService;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VMTemplateZoneDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.tags.ResourceTagVO;
import com.cloud.tags.dao.ResourceTagDao;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.AccountService;
import com.cloud.user.DomainService;
import com.cloud.user.SSHKeyPairVO;
import com.cloud.user.User;
import com.cloud.user.UserDataVO;
import com.cloud.user.dao.SSHKeyPairDao;
import com.cloud.user.dao.UserDataDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.EnumUtils;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.UuidUtils;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallbackWithException;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.NicVO;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.snapshot.VMSnapshotVO;
import com.cloud.vm.snapshot.dao.VMSnapshotDao;

public class ServerAdapter extends ManagerBase {
    private static final List<Storage.StoragePoolType> SUPPORTED_STORAGE_TYPES = Arrays.asList(
            Storage.StoragePoolType.Filesystem,
            Storage.StoragePoolType.NetworkFilesystem,
            Storage.StoragePoolType.SharedMountPoint
    );
    private static final String VM_TAG_KEY = "veeam_tag";
    private static final String WORKER_VM_GUEST_CPU_MODE = "host-passthrough";
    private static final String WORKER_VM_GUEST_OS = "Rocky Linux 9";
    private static final String WORKER_VM_IP_DETAIL = "worker.vm.ip";
    private static final String RESTORE_CONFIG = "restore.config";
    private static final String VM_NAME_IN_USE_MESSAGE =
            "Cannot add VM. The VM name is already in use, please choose a unique name and try again.";

    @Inject
    AccountService accountService;

    @Inject
    DataCenterDao dataCenterDao;

    @Inject
    DataCenterJoinDao dataCenterJoinDao;

    @Inject
    StoragePoolJoinDao storagePoolJoinDao;

    @Inject
    ClusterDao clusterDao;

    @Inject
    HostJoinDao hostJoinDao;

    @Inject
    StatsCollector statsCollector;

    @Inject
    NetworkDao networkDao;

    @Inject
    UserVmDao userVmDao;

    @Inject
    UserVmJoinDao userVmJoinDao;

    @Inject
    VMInstanceDao vmInstanceDao;

    @Inject
    VMInstanceDetailsDao vmInstanceDetailsDao;

    @Inject
    VolumeDao volumeDao;

    @Inject
    VolumeJoinDao volumeJoinDao;

    @Inject
    VolumeDetailsDao volumeDetailsDao;

    @Inject
    VolumeApiService volumeApiService;

    @Inject
    PrimaryDataStoreDao primaryDataStoreDao;

    @Inject
    ImageTransferDao imageTransferDao;

    @Inject
    KVMBackupExportService kvmBackupExportService;

    @Inject
    QueryService queryService;

    @Inject
    ServiceOfferingDao serviceOfferingDao;

    @Inject
    VMTemplateDao templateDao;

    @Inject
    VMTemplateZoneDao templateZoneDao;

    @Inject
    UserVmManager userVmManager;

    @Inject
    NicDao nicDao;

    @Inject
    ApiServerService apiServerService;

    @Inject
    AsyncJobDao asyncJobDao;

    @Inject
    AsyncJobJoinDao asyncJobJoinDao;

    @Inject
    VMSnapshotDao vmSnapshotDao;

    @Inject
    BackupDao backupDao;

    @Inject
    ResourceTagDao resourceTagDao;

    @Inject
    NetworkModel networkModel;

    @Inject
    ProjectManager projectManager;

    @Inject
    AffinityGroupDao affinityGroupDao;

    @Inject
    UserDataDao userDataDao;

    @Inject
    DomainService domainService;

    @Inject
    DomainDao domainDao;

    @Inject
    TaggedResourceService taggedResourceService;

    @Inject
    SSHKeyPairDao sshKeyPairDao;

    @Inject
    GuestOSDao guestOSDao;

    @Inject
    SecurityGroupDao securityGroupDao;

    @Inject
    SecurityGroupVMMapDao securityGroupVMMapDao;

    @Inject
    SharedFSService sharedFSService;

    @Inject
    AutoScaleVmGroupVmMapDao autoScaleVmGroupVmMapDao;

    @Inject
    DiskOfferingDao diskOfferingDao;

    protected static Map<String, Tag> getDummyTags() {
        Map<String, Tag> tags = new HashMap<>();
        Tag rootTag = ResourceTagVOToTagConverter.getRootTag();
        tags.put(rootTag.getId(), rootTag);
        return tags;
    }

    /**
     * Waits for the async job to reach a final state and returns it, or null if the job is not found.
     * Throws if the wait times out or is interrupted. Only the wait is abandoned in that case, the job
     * itself keeps running in the background and may still complete.
     */
    protected AsyncJobVO waitForJobCompletion(long jobId, long timeoutMillis) {
        final long start = System.nanoTime();
        final long deadline = start + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long sleepMillis = 500;
        while (true) {
            AsyncJobVO job = asyncJobDao.findByIdIncludingRemoved(jobId);
            if (job == null) {
                logger.warn("Async job with ID {} not found", jobId);
                return null;
            }
            if (job.getStatus().done()) {
                return job;
            }
            if (System.nanoTime() > deadline) {
                logger.warn("Timed out waiting for {} completion after {}s", job, getElapsedSeconds(start));
                throw new AsyncJobPendingException(job.getUuid(), String.format(
                        "Timed out waiting for job %s to complete after %ds, the job may still be running in the background",
                        job.getUuid(), getElapsedSeconds(start)));
            }
            try {
                Thread.sleep(sleepMillis);
                // back off gradually to reduce DB pressure
                sleepMillis = Math.min(5000, sleepMillis + 500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AsyncJobPendingException(job.getUuid(), String.format(
                        "Interrupted while waiting for job %s to complete after %ds, the job may still be running in the background",
                        job.getUuid(), getElapsedSeconds(start)));
            }
        }
    }

    /**
     * Waits for the async job to complete, up to the configured job wait timeout, and throws
     * {@link AsyncJobFailedException} if it did not succeed.
     * See {@link #waitForJobCompletion(long, long)} for timeout behaviour.
     */
    protected void waitForJobCompletion(AsyncJobJoinVO jobVo) {
        if (jobVo == null) {
            logger.warn("Async job not found");
            return;
        }
        final long start = System.nanoTime();
        AsyncJobVO job = waitForJobCompletion(jobVo.getId(),
                getJobWaitTimeoutMillis(VeeamControlService.JobWaitTimeout.value()));
        if (job == null || job.getStatus() == JobInfo.Status.SUCCEEDED) {
            return;
        }
        throw new AsyncJobFailedException(jobVo.getUuid(), String.format("Job %s %s after %ds: %s", jobVo.getUuid(),
                job.getStatus().name().toLowerCase(), getElapsedSeconds(start), getJobErrorText(job)));
    }

    /**
     * Converts the configured job wait timeout to milliseconds, falling back to the config's default
     * when the configured value is not positive.
     */
    protected long getJobWaitTimeoutMillis(Integer configuredSeconds) {
        if (configuredSeconds == null || configuredSeconds <= 0) {
            final int defaultSeconds = Integer.parseInt(VeeamControlService.JobWaitTimeout.defaultValue());
            logger.warn("Invalid value {} for {}, using default of {}s", configuredSeconds,
                    VeeamControlService.JobWaitTimeout.key(), defaultSeconds);
            return TimeUnit.SECONDS.toMillis(defaultSeconds);
        }
        return TimeUnit.SECONDS.toMillis(configuredSeconds);
    }

    protected static long getElapsedSeconds(long startNanos) {
        return TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startNanos);
    }

    protected static String getJobErrorText(AsyncJobVO job) {
        String result = job.getResult();
        if (StringUtils.isBlank(result)) {
            return "no error details available";
        }
        try {
            Object resultObject = ApiSerializerHelper.fromSerializedString(result);
            if (resultObject instanceof ExceptionResponse) {
                return ((ExceptionResponse) resultObject).getErrorText();
            }
        } catch (Exception e) {
            // fall back to the raw result
        }
        return result;
    }

    protected ApiServerService.AsyncCmdResult processAsyncCmdWithContext(BaseAsyncCmd cmd, Map<String, String> params)
            throws Exception {
        final CallContext ctx = CallContext.current();
        final long callerUserId = ctx.getCallingUserId();
        final Account caller = ctx.getCallingAccount();
        return apiServerService.processAsyncCmd(cmd, params, ctx, callerUserId, caller);
    }

    protected Account getOwnerForInstanceCreation(Vm request) {
        if (!VeeamControlService.InstanceRestoreAssignOwner.value()) {
            return null;
        }
        String accountUuid = request.getAccountId();
        if (StringUtils.isBlank(accountUuid)) {
            return null;
        }
        Account account = accountService.getActiveAccountByUuid(accountUuid);
        if (account == null) {
            logger.warn("Account with ID {} not found, unable to determine owner for VM creation request", accountUuid);
            return null;
        }
        return account;
    }

    protected Ternary<Long, String, Long> getOwnerDetailsForInstanceCreation(Account account) {
        if (account == null) {
            return new Ternary<>(null, null, null);
        }
        String accountName = account.getAccountName();
        Long projectId = null;
        if (Account.Type.PROJECT.equals(account.getType())) {
            Project project = projectManager.findByProjectAccountId(account.getId());
            if (project == null) {
                logger.warn("Project for {} not found, unable to determine owner for VM creation request", account);
                return new Ternary<>(null, null, null);
            }
            projectId = project.getId();
            accountName = null;
        }
        return new Ternary<>(account.getDomainId(), accountName, projectId);
    }

    protected Pair<List<Long>, String> getResourceOwnerFilters() {
        final Account caller = CallContext.current().getCallingAccount();
        final Account.Type type = caller.getType();
        if (Account.Type.ADMIN.equals(type)) {
            return new Pair<>(null, null);
        }
        List<Long> permittedAccountIds = null;
        String domainPath = null;
        if (Account.Type.DOMAIN_ADMIN.equals(type) || Account.Type.NORMAL.equals(type)) {
            permittedAccountIds = projectManager.listPermittedProjectAccounts(caller.getId());
            permittedAccountIds.add(caller.getId());
        }
        if (Account.Type.DOMAIN_ADMIN.equals(type)) {
            Domain domain = domainService.getDomain(caller.getDomainId());
            if (domain == null) {
                throw new InvalidParameterValueException("Invalid service account specified");
            }
            domainPath = domain.getPath();
        }
        if (Account.Type.PROJECT.equals(type)) {
            Project project = projectManager.findByProjectAccountId(caller.getId());
            if (project == null) {
                throw new InvalidParameterValueException("Invalid service account specified");
            }
            permittedAccountIds = new ArrayList<>();
            permittedAccountIds.add(caller.getId());
        }
        return new Pair<>(permittedAccountIds, domainPath);
    }

    protected Pair<List<Long>, List<Long>> getResourceOwnerFiltersWithDomainIds() {
        Pair<List<Long>, String> filters = getResourceOwnerFilters();
        if (StringUtils.isNotBlank(filters.second())) {
            return new Pair<>(filters.first(), domainDao.getDomainChildrenIds(filters.second()));
        }
        return new Pair<>(filters.first(), null);
    }

    protected ServiceOfferingVO getServiceOfferingFromRequest(com.cloud.dc.DataCenter zone, Account account,
                      String uuid, int cpu, int memory) {
        if (StringUtils.isBlank(uuid)) {
            return null;
        }
        ServiceOfferingVO offering = serviceOfferingDao.findByUuid(uuid);
        if (offering == null) {
            logger.warn("Service offering with ID {} linked with the VM request not found", uuid);
            return null;
        }
        try {
            accountService.checkAccess(account, offering, zone);
        } catch (PermissionDeniedException e) {
            logger.warn("{} linked with the VM request is not accessible for the account {} in zone: {}",
                    offering, account, zone);
            return null;
        }
        if (!offering.isCustomized() && (offering.getCpu() != cpu || offering.getRamSize() != memory)) {
            logger.warn("{} linked with the VM request has different CPU or memory than requested. Requested CPU: {}, requested memory: {}",
                    offering, cpu, memory);
            return null;
        }
        if (offering.isCustomized()) {
            Map<String, String> params = Map.of(
                    VmDetailConstants.CPU_NUMBER, String.valueOf(cpu),
                    VmDetailConstants.MEMORY, String.valueOf(memory)
            );
            try {
                userVmManager.validateCustomParameters(offering, params);
                offering.setCpu(cpu);
                offering.setRamSize(memory);
            } catch (InvalidParameterValueException e) {
                logger.warn("{} linked with the VM request is customized but does not support requested CPU or memory. Requested CPU: {}, requested memory: {}",
                        offering, cpu, memory);
                return null;
            }
        }
        if (VeeamControlService.InstanceEncryptVolumes.valueIn(zone.getId())) {
            DiskOfferingVO diskOfferingVO = diskOfferingDao.findById(offering.getDiskOfferingId());
            if (!diskOfferingVO.getEncrypt()) {
                logger.warn("{} is set to true, but {} linked with the VM request does not support encrypted volumes.",
                        VeeamControlService.InstanceEncryptVolumes.key(), offering);
                return null;
            }
        }
        return offering;
    }

    protected ServiceOffering getServiceOfferingIdForVmCreation(com.cloud.dc.DataCenter zone, Account account,
                    String serviceOfferingUuid, int cpu, int memory) {
        ServiceOfferingVO offering = getServiceOfferingFromRequest(zone, account, serviceOfferingUuid, cpu, memory);
        if (offering != null) {
            return offering;
        }
        ListServiceOfferingsCmd cmd = new ListServiceOfferingsCmd();
        ComponentContext.inject(cmd);
        cmd.setZoneId(zone.getId());
        cmd.setCpuNumber(cpu);
        cmd.setMemory(memory);
        if (VeeamControlService.InstanceEncryptVolumes.valueIn(zone.getId())) {
            logger.debug("{} is set to true, filtering service offerings that support encrypted volumes",
                    VeeamControlService.InstanceEncryptVolumes.key());
            cmd.setEncryptRoot(true);
        }
        ListResponse<ServiceOfferingResponse> offerings = queryService.searchForServiceOfferings(cmd);
        if (offerings.getResponses().isEmpty()) {
            return null;
        }
        String uuid = offerings.getResponses().get(0).getId();
        offering = serviceOfferingDao.findByUuid(uuid);
        if (offering.isCustomized()) {
            offering.setCpu(cpu);
            offering.setRamSize(memory);
        }
        return offering;
    }

    protected GuestOS getGuestOsForInstance(Vm request) {
        if (request.isWorkerVm()) {
            GuestOS os = guestOSDao.findOneByDisplayName(WORKER_VM_GUEST_OS);
            if (os == null) {
                logger.warn("Guest OS with name {} for worker VM not found, VM will be created with default guest OS",
                        WORKER_VM_GUEST_OS);
            }
            return os;
        }
        final String guestOsId = request.getGuestOsId();
        final String guestOsName = request.getGuestOsName();
        if (StringUtils.isAllBlank(guestOsId, guestOsName)) {
            return null;
        }
        GuestOS os = null;
        if (StringUtils.isNotBlank(guestOsId)) {
            os = guestOSDao.findByUuid(guestOsId);
        }
        if (os == null && StringUtils.isNotBlank(guestOsName)) {
            os = guestOSDao.findOneByDisplayName(guestOsName);
        }
        if (os == null) {
            logger.debug("Guest OS could not be identified with ID: {} and name: {} for the VM request",
                    guestOsId, guestOsName);
        }
        return os;
    }

    /**
     * Returns the template to create the Instance with, or null when the template is missing or not usable,
     * in which case the Instance is created with the blank KVM template
     * ({@link com.cloud.vm.VirtualMachineManager#KVM_BLANK_VM_TEMPLATE_NAME}).
     */
    protected VMTemplateVO getTemplateForInstanceCreation(String templateUuid, GuestOS guestOs,
                  com.cloud.dc.DataCenter zone, Account owner) {
        if (StringUtils.isBlank(templateUuid)) {
            return null;
        }
        VMTemplateVO template = templateDao.findByUuid(templateUuid);
        if (template == null) {
            logger.warn("Template with ID {} not found, VM will be created with the blank template and guest OS: {}",
                    templateUuid, guestOs);
            return null;
        }
        if (!isTemplateUsableForInstanceCreation(template, zone, owner)) {
            logger.warn("{} is not usable, VM will be created with the blank template and guest OS: {}",
                    template, guestOs);
            return null;
        }
        return template;
    }

    /**
     * Checks whether the template can be used to create an Instance for the owner in the zone: the template must
     * be active, available in the zone and the owner must have permission to use it.
     */
    protected boolean isTemplateUsableForInstanceCreation(VMTemplateVO template, com.cloud.dc.DataCenter zone,
                  Account owner) {
        if (!VirtualMachineTemplate.State.Active.equals(template.getState())) {
            logger.warn("{} is not active, current state: {}", template, template.getState());
            return false;
        }
        if (CollectionUtils.isEmpty(templateZoneDao.listByZoneTemplate(zone.getId(), template.getId()))) {
            logger.warn("{} is not available in zone {}", template, zone);
            return false;
        }
        try {
            accountService.checkAccess(owner, SecurityChecker.AccessType.UseEntry, false, template);
        } catch (PermissionDeniedException e) {
            logger.warn("{} is not accessible for the account {}: {}", template, owner, e.getMessage());
            return false;
        }
        return true;
    }

    protected List<String> getValidatedSshKeyPairNames(String sshKeyPairNames, Account owner) {
        if (StringUtils.isBlank(sshKeyPairNames)) {
            return null;
        }
        List<String> sshKeys = Arrays.stream(sshKeyPairNames.split(","))
                .map(String::trim)
                .filter(StringUtils::isNotEmpty)
                .collect(Collectors.toList());
        Account account = owner != null ? owner : CallContext.current().getCallingAccount();
        List<SSHKeyPairVO> keyPairs = sshKeyPairDao.findByNames(account.getId(), account.getDomainId(), sshKeys);
        List<String> validatedNames = keyPairs.stream().map(SSHKeyPairVO::getName).collect(Collectors.toList());
        if (sshKeys.size() != validatedNames.size()) {
            logger.warn("Some SSH key pairs specified in the VM creation request were not found for {}. " +
                            "Specified SSH key pairs: [{}], valid SSH key pairs: [{}]",
                    account, StringUtils.join(sshKeys, ","), StringUtils.join(validatedNames, ","));
        }
        return validatedNames;
    }

    protected AffinityGroupVO getValidatedAffinityGroup(String affinityGroupUuid) {
        if (StringUtils.isBlank(affinityGroupUuid)) {
            return null;
        }
        AffinityGroupVO group = affinityGroupDao.findByUuid(affinityGroupUuid);
        if (group == null) {
            logger.warn("Failed to find affinity group with ID {} specified in Instance creation request, " +
                    "skipping affinity group assignment", affinityGroupUuid);
            return null;
        }
        return group;
    }

    protected UserDataVO getValidatedUserdata(String userdataUuid) {
        if (StringUtils.isBlank(userdataUuid)) {
            return null;
        }
        UserDataVO userDataVO = userDataDao.findByUuid(userdataUuid);
        if (userDataVO == null) {
            logger.warn("Failed to find userdata with ID {} specified in Instance creation request, " +
                    "skipping userdata assignment", userdataUuid);
            return null;
        }
        return userDataVO;
    }

    protected SecurityGroupVO getValidatedSecurityGroup(String securityGroupUuid) {
        if (StringUtils.isBlank(securityGroupUuid)) {
            return null;
        }
        SecurityGroupVO group = securityGroupDao.findByUuid(securityGroupUuid);
        if (group == null) {
            logger.warn("Failed to find security group with ID {} specified in Instance creation request, " +
                    "skipping its assignment", securityGroupUuid);
            return null;
        }
        return group;
    }

    protected List<Long> getValidatedSecurityGroups(List<String> uuids, long vmId) {
        if (CollectionUtils.isEmpty(uuids)) {
            return null;
        }
        List<SecurityGroupVO> instanceGroups = getSecurityGroupsForInstance(vmId);
        Set<Long> existingIds = CollectionUtils.isNotEmpty(instanceGroups)
                ? instanceGroups.stream().map(SecurityGroupVO::getId).collect(Collectors.toSet())
                : new HashSet<>();
        Set<Long> requestedIds = uuids.stream()
                .map(uuid -> {
                    SecurityGroupVO group = getValidatedSecurityGroup(uuid);
                    return group != null ? group.getId() : null;
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (CollectionUtils.isEmpty(requestedIds)) {
            return null;
        }
        Set<Long> mergedIds = new HashSet<>(existingIds);
        mergedIds.addAll(requestedIds);
        if (mergedIds.equals(existingIds)) {
            return null;
        }
        return new ArrayList<>(mergedIds);
    }

    protected String getValidatedInstanceType(Vm request) {
        String instanceType = StringUtils.trimToNull(request.getInstanceType());
        if (StringUtils.isEmpty(request.getInstanceType())) {
            return null;
        }
        if (!UserVmManager.SHAREDFSVM.equals(instanceType)) {
            logger.warn("{} is not supported for restore, returning null Instance type");
            return null;
        }
        if (StringUtils.isBlank(request.getSharedFSId())) {
            logger.warn("Shared Filesystem ID not available, returning null Instance type");
            return null;
        }
        SharedFS sharedFS = sharedFSService.getSharedFSByUuid(request.getSharedFSId());
        if (sharedFS == null) {
            logger.warn("Shared Filesystem for ID: {} not found, returning null Instance type", request.getSharedFSId());
            return null;
        }
        UserVmVO existingVm = userVmDao.findById(sharedFS.getVmId());
        if (existingVm != null) {
            logger.error("{} already has a {}, returning null Instance type", sharedFS, existingVm);
            return null;
        }
        return instanceType;
    }

    protected UserVm createVmWithForRestoreIfNeeded(DeployVMCmdByAdmin cmd, Vm request) {
        return Transaction.execute((TransactionCallbackWithException<UserVm, CloudRuntimeException>) status -> {
            final String uuid = request.getInstanceId();
            if (StringUtils.isNotBlank(uuid)) {
                logger.debug("UUID for new VM needs to be {}", uuid);
                updateOldInstanceUuid(uuid);
                cmd.setCustomId(uuid);
            }
            try {
                return userVmManager.createVirtualMachine(cmd);
            } catch (InsufficientCapacityException | ResourceUnavailableException |
                     ResourceAllocationException | CloudRuntimeException e) {
                throw new CloudRuntimeException("Failed to create VM: " + e.getMessage(), e);
            }
        });
    }

    private void updateOldInstanceUuid(String uuid) {
        UserVmVO oldVM = userVmDao.findByUuidIncludingRemoved(uuid);
        if (oldVM == null) {
            return;
        }
        if (oldVM.getRemoved() == null) {
            logger.error("Found existing VM with the UUID from request data and it is not removed. Cannot " +
                    "proceed with UUID update. VM with conflicting UUID: {}", oldVM);
            throw new CloudRuntimeException("VM with ID " + uuid + " already exists and is not removed. Cannot proceed with VM creation for restore.");
        }
        logger.debug("Found removed VM with UUID from request data. Updating its UUID to a new random " +
                "value to free up the requested UUID for the new VM. Old VM: {}", uuid, oldVM);
        UserVmVO updateObj = userVmDao.createForUpdate(oldVM.getId());
        updateObj.setUuid(UUID.randomUUID().toString());
        userVmDao.update(updateObj.getId(), updateObj);
    }

    protected Pair<Vm, UserVm> createInstance(com.cloud.dc.DataCenter zone, Long clusterId, Account owner, Long domainId,
                String accountName, Long projectId, String name, String displayName, String serviceOfferingUuid,
                int cpu, int memory, String templateUuid, GuestOS guestOs, String userdata, ApiConstants.BootType bootType,
                ApiConstants.BootMode bootMode, Vm request) {
        final String affinityGroupId = request.getAffinityGroupId();
        final String userDataId = request.getUserDataId();
        final String sshKeyPairNames = request.getSshKeyPairNames();
        final Map<String, String> details = request.getDetails();
        Account account = owner != null ? owner : CallContext.current().getCallingAccount();
        ServiceOffering serviceOffering = getServiceOfferingIdForVmCreation(zone, account, serviceOfferingUuid, cpu,
                memory);
        if (serviceOffering == null) {
            throw new CloudRuntimeException("No service offering found for VM creation with specified CPU and memory");
        }
        DeployVMCmdByAdmin cmd = new DeployVMCmdByAdmin();
        cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
        ComponentContext.inject(cmd);
        cmd.setZoneId(zone.getId());
        cmd.setClusterId(clusterId);
        if (domainId != null && StringUtils.isNotEmpty(accountName)) {
            cmd.setDomainId(domainId);
            cmd.setAccountName(accountName);
        }
        if (projectId != null) {
            cmd.setProjectId(projectId);
        }
        cmd.setName(name);
        if (displayName != null) {
            cmd.setDisplayName(displayName);
        }
        cmd.setServiceOfferingId(serviceOffering.getId());
        if (StringUtils.isNotEmpty(userdata)) {
            cmd.setUserData(Base64.getEncoder().encodeToString(userdata.getBytes(StandardCharsets.UTF_8)));
        }
        if (bootType != null) {
            cmd.setBootType(bootType.toString());
        }
        if (bootMode != null) {
            cmd.setBootMode(bootMode.toString());
        }
        VMTemplateVO template = getTemplateForInstanceCreation(templateUuid, guestOs, zone, account);
        if (template != null) {
            cmd.setTemplateId(template.getId());
        } else if (guestOs != null) {
            CallContext.current().putContextParameter(ApiConstants.OS_ID, guestOs);
        }
        AffinityGroupVO group = getValidatedAffinityGroup(affinityGroupId);
        if (group != null) {
            cmd.setAffinityGroupIds(List.of(group.getId()));
        }
        UserDataVO userData = getValidatedUserdata(userDataId);
        if (userData != null) {
            cmd.setUserDataId(userData.getId());
        }
        if (StringUtils.isNotBlank(sshKeyPairNames)) {
            cmd.setSshKeyPairNames(getValidatedSshKeyPairNames(sshKeyPairNames, owner));
        }
        final String instanceType = getValidatedInstanceType(request);
        cmd.setInstanceType(StringUtils.trimToNull(instanceType));
        cmd.setHypervisor(Hypervisor.HypervisorType.KVM.name());
        Map<String, String> instanceDetails = getDetailsForInstanceCreation(request, serviceOffering, details);
        if (MapUtils.isNotEmpty(instanceDetails)) {
            Map<Integer, Map<String, String>> map = new HashMap<>();
            map.put(0, instanceDetails);
            cmd.setDetails(map);
        }
        cmd.setBlankInstance(true);
        UserVm vm = createVmWithForRestoreIfNeeded(cmd, request);
        vm = userVmManager.finalizeCreateVirtualMachine(vm.getId());
        UserVmJoinVO vo = userVmJoinDao.findById(vm.getId());
        Vm vmObj = UserVmJoinVOToVmConverter.toVm(vo, this::getHostById, this::getDetailsByInstanceId,
                this::listTagsByInstanceId, this::listDiskAttachmentsByInstanceId, this::listNicsByInstance,
                null, null, false);
        return new Pair<>(vmObj, vm);
    }

    @NotNull
    protected static Map<String, String> getDetailsForInstanceCreation(Vm request, ServiceOffering serviceOffering,
                           Map<String, String> existingDetails) {
        Map<String, String> details = new HashMap<>();
        List<String> detailsTobeSkipped = List.of(
                ApiConstants.BootType.BIOS.toString(),
                ApiConstants.BootType.UEFI.toString());
        if (MapUtils.isNotEmpty(existingDetails)) {
            for (Map.Entry<String, String> entry : existingDetails.entrySet()) {
                if (detailsTobeSkipped.contains(entry.getKey())) {
                    continue;
                }
                details.put(entry.getKey(), entry.getValue());
            }
        }
        if (request.isWorkerVm()) {
            // Assumption: Only worker VM will have userdata and it needs CPU mode
            details.put(VmDetailConstants.GUEST_CPU_MODE, WORKER_VM_GUEST_CPU_MODE);
        }
        if (serviceOffering.isCustomized()) {
            details.put(VmDetailConstants.CPU_NUMBER, String.valueOf(serviceOffering.getCpu()));
            details.put(VmDetailConstants.MEMORY, String.valueOf(serviceOffering.getRamSize()));
            if (serviceOffering.getSpeed() == null && !details.containsKey(VmDetailConstants.CPU_SPEED)) {
                details.put(VmDetailConstants.CPU_SPEED, String.valueOf(1000));
            }
        }
        return details;
    }

    protected void saveInstanceAdditionalDetails(Vm request, UserVm vm) {
        if (request.isWorkerVm()) {
            Optional<String> ip = CloudConfigUtil.extractIpv4Address(
                    request.getInitialization().getCustomScript());
            if (ip.isPresent() && StringUtils.isNotBlank(ip.get())) {
                logger.debug("Saving worker VM IP {} in details for {}", ip.get(), vm);
                vmInstanceDetailsDao.addDetail(vm.getId(), WORKER_VM_IP_DETAIL, ip.get(), false);
            }
            return;
        }
        saveInstanceRestoreConfig(request, vm);
    }

    protected void saveInstanceRestoreConfig(Vm request, UserVm vm) {
        if (StringUtils.isBlank(request.getAccountId())) {
            return;
        }
        if (accountService.getAccountByUuid(request.getAccountId()) == null) {
            return;
        }
        String restoreConfig = OvfXmlUtil.getConfigMetadataXml(request, logger);
        if (StringUtils.isBlank(restoreConfig)) {
            return;
        }
        logger.debug("Saving restore config: {} in details for {}", restoreConfig, vm);
        vmInstanceDetailsDao.addDetail(vm.getId(), RESTORE_CONFIG, restoreConfig, false);
    }

    protected void removeInstanceRestoreConfig(UserVm vm) {
        vmInstanceDetailsDao.removeDetail(vm.getId(), RESTORE_CONFIG);
    }

    protected void removeInstanceWorkerVmIp(UserVm vm) {
        vmInstanceDetailsDao.removeDetail(vm.getId(), WORKER_VM_IP_DETAIL);
    }

    protected void processInstanceRestoreConfigIfNeeded(UserVm userVm, Volume volume) {
        VMInstanceDetailVO detail = vmInstanceDetailsDao.findDetail(userVm.getId(), RESTORE_CONFIG);
        if (detail == null) {
            return;
        }
        String config = detail.getValue();
        if (StringUtils.isAnyBlank(userVm.getUserVmType(), config)) {
            removeInstanceRestoreConfig(userVm);
            return;
        }
        Vm vm = OvfXmlUtil.parseVmRestoreConfig(config, logger);
        if (StringUtils.isAnyBlank(vm.getSharedFSId(), vm.getSharedFsVolumeName())) {
            removeInstanceRestoreConfig(userVm);
            return;
        }
        if (!vm.getSharedFsVolumeName().equals(volume.getName())) {
            return;
        }
        removeInstanceRestoreConfig(userVm);
        SharedFS sharedFS = sharedFSService.getSharedFSByUuid(vm.getSharedFSId());
        if (sharedFS == null) {
            logger.warn("Shared Filesystem with ID {} specified in the restore config for {} not found, unable to restore Instance for Shared Filesystem",
                    vm.getSharedFSId(), userVm);
            return;
        }
        UserVm existingVm = userVmDao.findById(sharedFS.getId());
        if (existingVm != null) {
            logger.error("{} specified in the restore config for {} is already associated with {}, unable to restore Instance for Shared Filesystem",
                    sharedFS, userVm, existingVm);
        }
        sharedFSService.updateSharedFSPostRestore(sharedFS.getId(), volume.getId());
    }

    /**
     * For a same location restore, checks the host name against the networks of the NICs in the request's OVF
     * before the Instance is created. CloudStack requires host names to be unique within a network, so a conflict
     * would otherwise only fail the later NIC attach. Other restores may attach NICs to different networks, so
     * they are left to CloudStack's own check at NIC attach.
     */
    protected void checkInstanceNameUniqueInRestoreNetworks(final Vm request, final String hostName, final long zoneId) {
        if (!request.isSameLocationRestore()) {
            return;
        }
        final String config = OvfXmlUtil.getConfigMetadataXml(request, logger);
        for (String networkId : OvfXmlUtil.getVmNicNetworkIdsFromConfig(config, logger)) {
            final NetworkVO network = networkDao.findByUuid(networkId);
            if (network == null || network.getDataCenterId() != zoneId) {
                continue;
            }
            if (vmInstanceDao.listDistinctHostNames(network.getId()).contains(hostName)) {
                throw new ResourceConflictException(String.format("%s Network %s already has an Instance with host name: %s",
                        VM_NAME_IN_USE_MESSAGE, network.getName(), hostName));
            }
        }
    }

    protected Pair<String, String> getValidatedInstanceNicDetails(final String config, final NetworkVO network) {
        if (ObjectUtils.anyNull(config, network) || StringUtils.isBlank(config)) {
            return new Pair<>(null, null);
        }
        Pair<String, String> result = OvfXmlUtil.getVmNicDetailFromStoredConfig(config, network.getUuid(), logger);
        String mac = StringUtils.trimToNull(result.first());
        String ip4Address = StringUtils.trimToNull(result.second());
        NicVO nic = null;
        if (mac != null) {
            nic = nicDao.findByNetworkIdAndMacAddress(network.getId(), mac);
            if (nic != null) {
                logger.warn("MAC address {} specified in the restore config for {} is already in use by {}, ignoring it",
                        mac, network, nic);
                mac = null;
                if (!Objects.equals(ip4Address, nic.getIPv4Address())) {
                    nic = null;
                }
            }
        }
        if (ip4Address != null) {
            if (nic == null) {
                nic = nicDao.findNonPlaceHolderByIp4AddressAndNetworkId(ip4Address, network.getId());
            }
            if (nic != null) {
                logger.warn("IPv4 address {} specified in the restore config for {} is already in use by {}, ignoring it",
                        ip4Address, network, nic);
                mac = null;
                if (Objects.equals(ip4Address, nic.getIPv4Address())) {
                    ip4Address = null;
                }
            }
        }
        return new Pair<>(mac, ip4Address);
    }

    protected void updateInstanceSecurityGroupsIfNeeded(final UserVmVO vmVo, final String config, final NetworkVO network) {
        if (ObjectUtils.anyNull(config, network) || StringUtils.isBlank(config)) {
            return;
        }
        Vm vm = OvfXmlUtil.parseVmRestoreConfig(config, logger);
        if (CollectionUtils.isEmpty(vm.getSecurityGroupIds())) {
            return;
        }
        List<Long> securityGroupIds = getValidatedSecurityGroups(vm.getSecurityGroupIds(), vmVo.getId());
        if (CollectionUtils.isEmpty(securityGroupIds)) {
            return;
        }
        if (!networkModel.areServicesSupportedInNetwork(network.getId(), NetworkVO.Service.SecurityGroup)) {
            logger.debug("{} does not support security groups, will try with remaining networks for {}", network, vmVo);
            return;
        }
        UpdateVMCmd cmd = new UpdateVMCmd();
        ComponentContext.inject(cmd);
        cmd.setId(vmVo.getId());
        cmd.setSecurityGroupIdList(securityGroupIds);
        try {
            userVmManager.updateVirtualMachine(cmd);
        } catch (ResourceUnavailableException | InsufficientCapacityException e) {
            throw new CloudRuntimeException("Failed to add security group(s) due to: " + e.getMessage());
        }
    }

    protected static long getProvisionedSizeInGb(String sizeStr) {
        long provisionedSizeInGb;
        try {
            provisionedSizeInGb = Long.parseLong(sizeStr);
        } catch (NumberFormatException ex) {
            throw new InvalidParameterValueException("Invalid provisioned size: " + sizeStr);
        }
        if (provisionedSizeInGb <= 0) {
            throw new InvalidParameterValueException("Provisioned size must be greater than zero");
        }
        // round-up provisionedSizeInGb to the next whole GB
        long GB = 1024L * 1024L * 1024L;
        provisionedSizeInGb = Math.max(1L, (provisionedSizeInGb + GB - 1) / GB);
        return provisionedSizeInGb;
    }

    protected Long getVolumePhysicalSize(VolumeJoinVO vo) {
        return volumeApiService.getVolumePhysicalSize(vo.getFormat(), vo.getPath(), vo.getChainInfo());
    }

    @NotNull
    protected Disk createDisk(Account serviceAccount, StoragePoolVO pool, String name, Long diskOfferingId, long sizeInGb, Long initialSize) {
        Volume volume;
        try {
            volume = volumeApiService.allocVolume(serviceAccount.getId(), pool.getDataCenterId(), diskOfferingId, null,
                    null, name, sizeInGb, null, null, null, null, null);
        } catch (ResourceAllocationException e) {
            throw new CloudRuntimeException(e.getMessage(), e);
        }
        if (volume == null) {
            throw new CloudRuntimeException("Failed to create volume");
        }
        volume = volumeApiService.createVolume(volume.getId(), null, null, pool.getId(), true);
        if (initialSize != null) {
            volumeDetailsDao.addDetail(volume.getId(), ApiConstants.VIRTUAL_SIZE, String.valueOf(initialSize), true);
        }

        // Implementation for creating a Disk resource
        return VolumeJoinVOToDiskConverter.toDisk(volumeJoinDao.findById(volume.getId()), this::getVolumePhysicalSize);
    }

    protected List<Nic> listNicsByInstance(final long instanceId, final String instanceUuid) {
        List<NicVO> nics = nicDao.listByVmId(instanceId);
        return NicVOToNicConverter.toNicList(nics, instanceUuid, this::getNetworkById);
    }

    protected List<Nic> listNicsByInstance(final UserVmJoinVO vo) {
        return listNicsByInstance(vo.getId(), vo.getUuid());
    }

    protected boolean accountCannotAccessNetwork(NetworkVO networkVO, long accountId) {
        Account account = accountService.getActiveAccountById(accountId);
        try {
            networkModel.checkNetworkPermissions(account, networkVO);
            return false;
        } catch (CloudRuntimeException e) {
            logger.debug("{} cannot access {}: {}", account, networkVO, e.getMessage());
        }
        return true;
    }

    protected void assignVmToAccount(UserVmVO vmVO, long accountId) {
        Account account = accountService.getActiveAccountById(accountId);
        if (account == null) {
            throw new InvalidParameterValueException("Account with ID " + accountId + " not found");
        }
        try {
            AssignVMCmd cmd = new AssignVMCmd();
            ComponentContext.inject(cmd);
            cmd.setVirtualMachineId(vmVO.getId());
            cmd.setDomainId(account.getDomainId());
            if (Account.Type.PROJECT.equals(account.getType())) {
                Project project = projectManager.findByProjectAccountId(account.getId());
                if (project == null) {
                    throw new InvalidParameterValueException("Project for " + account + " not found");
                }
                cmd.setProjectId(project.getId());
            } else {
                cmd.setAccountName(account.getAccountName());
            }
            cmd.setSkipNetwork(true);
            userVmManager.moveVmToUser(cmd);
        } catch (ResourceAllocationException | CloudRuntimeException | ResourceUnavailableException |
                 InsufficientCapacityException e) {
            logger.error("Failed to assign {} to {}: {}", vmVO, account, e.getMessage(), e);
        }
    }

    protected ImageTransfer createImageTransfer(Long backupId, Long volumeId, Direction direction, Format format) {
        org.apache.cloudstack.backup.ImageTransfer imageTransfer =
                kvmBackupExportService.createImageTransfer(volumeId, backupId, direction, format);
        ImageTransferVO imageTransferVO = imageTransferDao.findById(imageTransfer.getId());
        return ImageTransferVOToImageTransferConverter.toImageTransfer(imageTransferVO, this::getHostById,
                this::getVolumeById);
    }

    protected DataCenterJoinVO getZoneById(Long zoneId) {
        if (zoneId == null) {
            return null;
        }
        return dataCenterJoinDao.findById(zoneId);
    }

    protected HostJoinVO getHostById(Long hostId) {
        if (hostId == null) {
            return null;
        }
        return hostJoinDao.findById(hostId);
    }

    protected VolumeJoinVO getVolumeById(Long volumeId) {
        if (volumeId == null) {
            return null;
        }
        return volumeJoinDao.findById(volumeId);
    }

    protected NetworkVO getNetworkById(Long networkId) {
        if (networkId == null) {
            return null;
        }
        return networkDao.findById(networkId);
    }

    protected Map<String, String> getDetailsByInstanceId(Long instanceId) {
        return vmInstanceDetailsDao.listDetailsKeyPairs(instanceId, true);
    }

    protected SharedFS getSharedFSForInstance(UserVmJoinVO vo) {
        if (vo == null || !UserVmManager.SHAREDFSVM.equals(vo.getUserVmType())) {
            return null;
        }
        return sharedFSService.getSharedFSForVmId(vo.getId());
    }

    protected List<SecurityGroupVO> getSecurityGroupsForInstance(long vmId) {
        List<SecurityGroupVMMapVO> mappings = securityGroupVMMapDao.listByInstanceId(vmId);
        if (CollectionUtils.isEmpty(mappings)) {
            return null;
        }
        return securityGroupDao.listByIds(
                mappings.stream()
                        .map(SecurityGroupVMMapVO::getSecurityGroupId)
                        .collect(Collectors.toList()));
    }

    protected void validateInstanceBackupConditions(UserVm vm) {
        List<AutoScaleVmGroupVmMapVO> asGroupVmVOs = autoScaleVmGroupVmMapDao.listByVm(vm.getId());
        if (CollectionUtils.isNotEmpty(asGroupVmVOs)) {
            throw new CloudRuntimeException("Instance is part of an AutoScale group, unable to proceed with backup");
        }
    }

    public Pair<User, Account> getServiceAccount() {
        String serviceAccountUuid = VeeamControlService.ServiceAccountId.value();
        if (StringUtils.isEmpty(serviceAccountUuid)) {
            throw new CloudRuntimeException("Service account is not configured, unable to proceed");
        }
        Account account = accountService.getActiveAccountByUuid(serviceAccountUuid);
        if (account == null) {
            throw new CloudRuntimeException("Service account with ID " + serviceAccountUuid + " not found, unable to proceed");
        }
        User user = accountService.getOneActiveUserForAccount(account);
        if (user == null) {
            throw new CloudRuntimeException("No active user found for service account with ID " + serviceAccountUuid);
        }
        return new Pair<>(user, account);
    }

    @ApiAccess(command = ListZonesCmd.class)
    public List<DataCenter> listAllDataCenters(Long offset, Long limit) {
        Filter filter = new Filter(DataCenterJoinVO.class, "id", true, offset, limit);
        final List<DataCenterJoinVO> clusters = dataCenterJoinDao.listByIds(
                kvmBackupExportService.listCompatibleDataCenterIds(), filter);
        return DataCenterJoinVOToDataCenterConverter.toDCList(clusters);
    }

    @ApiAccess(command = ListZonesCmd.class)
    public DataCenter getDataCenter(String uuid) {
        final DataCenterJoinVO vo = dataCenterJoinDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("DataCenter with ID " + uuid + " not found");
        }
        return  DataCenterJoinVOToDataCenterConverter.toDataCenter(vo);
    }

    @ApiAccess(command = ListStoragePoolsCmd.class)
    public List<StorageDomain> listStorageDomainsByDcId(final String uuid, final String nameLikePattern, final Long offset,
            final Long limit) {
        final DataCenterVO dataCenterVO = dataCenterDao.findByUuid(uuid);
        if (dataCenterVO == null) {
            throw new InvalidParameterValueException("DataCenter with ID " + uuid + " not found");
        }
        return listStorageDomainsByDcIds(List.of(dataCenterVO.getId()), nameLikePattern, offset, limit);
    }

    @ApiAccess(command = ListStoragePoolsCmd.class)
    public List<StorageDomain> listAllStorageDomains(final String nameLikePattern, final Long offset, final Long limit) {
        return listStorageDomainsByDcIds(kvmBackupExportService.listCompatibleDataCenterIds(), nameLikePattern, offset, limit);
    }

    protected List<StorageDomain> listStorageDomainsByDcIds(final List<Long> dcIds, final String nameLikePattern,
            final Long offset, final Long limit) {
        Filter filter = new Filter(StoragePoolJoinVO.class, "id", true, offset, limit);
        List<StoragePoolJoinVO> storagePoolVOS = storagePoolJoinDao.listAvailableByZonesHypervisorAndType(dcIds,
                Hypervisor.HypervisorType.KVM, SUPPORTED_STORAGE_TYPES, nameLikePattern, filter);
        return StoreVOToStorageDomainConverter.toStorageDomainListFromPools(storagePoolVOS);
    }

    @ApiAccess(command = ListStoragePoolsCmd.class)
    public StorageDomain getStorageDomain(final String uuid) {
        final StoragePoolVO pool = primaryDataStoreDao.findByUuid(uuid);
        if (pool == null) {
            throw new InvalidParameterValueException("Storage domain with ID " + uuid + " not found");
        }
        final List<StoragePoolJoinVO> poolViews = storagePoolJoinDao.newStoragePoolView(pool);
        if (CollectionUtils.isEmpty(poolViews)) {
            throw new InvalidParameterValueException("Storage domain with ID " + uuid + " not found");
        }
        return StoreVOToStorageDomainConverter.toStorageDomain(poolViews.get(0));
    }

    @ApiAccess(command = ListNetworksCmd.class)
    public List<Network> listNetworksByDcId(final String uuid, final Long offset, final Long limit) {
        final DataCenterJoinVO dataCenterVO = dataCenterJoinDao.findByUuid(uuid);
        if (dataCenterVO == null) {
            throw new InvalidParameterValueException("DataCenter with ID " + uuid + " not found");
        }
        Filter filter = new Filter(NetworkVO.class, "id", true, offset, limit);
        List<NetworkVO> networks = networkDao.listByZoneAndTrafficType(dataCenterVO.getId(), Networks.TrafficType.Guest, filter);
        return NetworkVOToNetworkConverter.toNetworkList(networks, (dcId) -> dataCenterVO);
    }

    @ApiAccess(command = ListClustersCmd.class)
    public List<Cluster> listAllClusters(Long offset, Long limit) {
        Filter filter = new Filter(ClusterVO.class, "id", true, offset, limit);
        final List<ClusterVO> clusters = clusterDao.listByZonesAndHypervisorType(
                kvmBackupExportService.listCompatibleDataCenterIds(), Hypervisor.HypervisorType.KVM, filter);
        return ClusterVOToClusterConverter.toClusterList(clusters, this::getZoneById);
    }

    @ApiAccess(command = ListClustersCmd.class)
    public Cluster getCluster(String uuid) {
        final ClusterVO vo = clusterDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Cluster with ID " + uuid + " not found");
        }
        return ClusterVOToClusterConverter.toCluster(vo, this::getZoneById);
    }

    @ApiAccess(command = ListHostsCmd.class)
    public List<Host> listAllHosts(boolean includeStatistics, Long offset, Long limit) {
        Filter filter = new Filter(HostJoinVO.class, "id", true, offset, limit);
        final List<HostJoinVO> hosts = hostJoinDao.listAvailableRoutingByZonesAndHypervisor(
                kvmBackupExportService.listCompatibleDataCenterIds(), Hypervisor.HypervisorType.KVM, filter);
        return HostJoinVOToHostConverter.toHostList(hosts, includeStatistics ? this::getHostStats : null);
    }

    @ApiAccess(command = ListHostsCmd.class)
    public Host getHost(String uuid, boolean includeStatistics) {
        final HostJoinVO vo = getHostJoinVOByUuid(uuid);
        return HostJoinVOToHostConverter.toHost(vo, includeStatistics ? this::getHostStats : null);
    }

    @ApiAccess(command = ListHostsCmd.class)
    public List<Statistic> listHostStatistics(String uuid) {
        final HostJoinVO vo = getHostJoinVOByUuid(uuid);
        return HostJoinVOToHostConverter.toStatistics(vo, getHostStats(vo.getId()));
    }

    protected HostJoinVO getHostJoinVOByUuid(String uuid) {
        final HostJoinVO vo = hostJoinDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Host with ID " + uuid + " not found");
        }
        return vo;
    }

    protected HostStats getHostStats(Long hostId) {
        return statsCollector.getHostStats(hostId);
    }

    @ApiAccess(command = ListNetworksCmd.class)
    public List<Network> listAllNetworks(Long offset, Long limit) {
        Filter filter = new Filter(NetworkVO.class, "id", true, offset, limit);
        Pair<List<Long>, List<Long>> ownerDetails = getResourceOwnerFiltersWithDomainIds();
        final List<NetworkVO> networks = networkDao.listByZonesTrafficTypeAndOwners(
                kvmBackupExportService.listCompatibleDataCenterIds(), Networks.TrafficType.Guest,
                ownerDetails.first(), ownerDetails.second(), filter);
        return NetworkVOToNetworkConverter.toNetworkList(networks, this::getZoneById);
    }

    @ApiAccess(command = ListNetworksCmd.class)
    public Network getNetwork(String uuid) {
        final NetworkVO vo = networkDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Network with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return NetworkVOToNetworkConverter.toNetwork(vo, this::getZoneById);
    }

    @ApiAccess(command = ListNetworksCmd.class)
    public List<VnicProfile> listAllVnicProfiles(Long offset, Long limit) {
        Filter filter = new Filter(NetworkVO.class, "id", true, offset, limit);
        Pair<List<Long>, List<Long>> ownerDetails = getResourceOwnerFiltersWithDomainIds();
        final List<NetworkVO> networks = networkDao.listByZonesTrafficTypeAndOwners(
                kvmBackupExportService.listCompatibleDataCenterIds(), Networks.TrafficType.Guest,
                ownerDetails.first(), ownerDetails.second(), filter);
        return NetworkVOToVnicProfileConverter.toVnicProfileList(networks, this::getZoneById);
    }

    @ApiAccess(command = ListNetworksCmd.class)
    public VnicProfile getVnicProfile(String uuid) {
        final NetworkVO vo = networkDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Nic profile with ID " + uuid + " not found");
        }
        return NetworkVOToVnicProfileConverter.toVnicProfile(vo, this::getZoneById);
    }

    @ApiAccess(command = ListVMsCmd.class)
    public List<Vm> listAllInstances(boolean includeTags, boolean includeDisks, boolean includeNics,
                 boolean allContent, Long offset, Long limit) {
        Filter filter = new Filter(UserVmJoinVO.class, "id", true, offset, limit);
        Pair<List<Long>, String> ownerDetails = getResourceOwnerFilters();
        List<UserVmJoinVO> vms = userVmJoinDao.listByZonesHypervisorNotTypesAndOwners(
                kvmBackupExportService.listCompatibleDataCenterIds(), Hypervisor.HypervisorType.KVM,
                Arrays.asList(UserVmManager.CKS_NODE), ownerDetails.first(), ownerDetails.second(), filter);
        return UserVmJoinVOToVmConverter.toVmList(vms,
                this::getHostById,
                this::getDetailsByInstanceId,
                (includeTags || allContent) ? this::listTagsByInstanceId : null,
                (includeDisks || allContent) ? this::listDiskAttachmentsByInstanceId : null,
                (includeNics || allContent) ? this::listNicsByInstance : null,
                allContent ? this::getSharedFSForInstance: null,
                allContent ? this::getSecurityGroupsForInstance: null,
                allContent);
    }

    public boolean instanceExists(String uuid) {
        return userVmDao.findByUuid(uuid) != null;
    }

    @ApiAccess(command = ListVMsCmd.class)
    public Vm getInstance(String uuid, boolean includeTags, boolean includeDisks, boolean includeNics,
              boolean allContent) {
        UserVmJoinVO vo = userVmJoinDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        return UserVmJoinVOToVmConverter.toVm(vo,
                this::getHostById,
                this::getDetailsByInstanceId,
                (includeTags || allContent) ? this::listTagsByInstanceId : null,
                (includeDisks || allContent) ? this::listDiskAttachmentsByInstanceId : null,
                (includeNics || allContent) ? this::listNicsByInstance : null,
                allContent ? this::getSharedFSForInstance: null,
                allContent ? this::getSecurityGroupsForInstance: null,
                allContent);
    }

    @ApiAccess(command = DeployVMCmd.class)
    public Vm createInstance(Vm request) {
        if (request == null) {
            throw new InvalidParameterValueException("Request VM data is empty");
        }
        logger.debug("VM create request [worker-vm: {}]", request.isWorkerVm());
        OvfXmlUtil.updateFromConfiguration(request);
        String name = request.getName();
        if (StringUtils.isBlank(name)) {
            throw new InvalidParameterValueException("Invalid name specified for the VM");
        }
        String displayName = name;
        name = name.replace("_", "-");
        Long zoneId = null;
        Long clusterId = null;
        if (request.getCluster() != null && StringUtils.isNotEmpty(request.getCluster().getId())) {
            ClusterVO clusterVO = clusterDao.findByUuid(request.getCluster().getId());
            if (clusterVO != null) {
                zoneId = clusterVO.getDataCenterId();
                clusterId = clusterVO.getId();
            }
        }
        if (zoneId == null) {
            throw new InvalidParameterValueException("Failed to determine datacenter for VM creation request");
        }
        DataCenterVO zone = dataCenterDao.findById(zoneId);
        if (zone == null) {
            throw new InvalidParameterValueException("DataCenter could not be determined for the request");
        }
        checkInstanceNameUniqueInRestoreNetworks(request, name, zone.getId());
        Integer cpu = null;
        try {
            cpu = Integer.valueOf(request.getCpu().getTopology().getSockets());
        } catch (Exception ignored) {
        }
        if (cpu == null) {
            throw new InvalidParameterValueException("CPU topology sockets must be specified");
        }
        Long memory = null;
        try {
            memory = Long.valueOf(request.getMemory());
        } catch (Exception ignored) {
        }
        if (memory == null) {
            throw new InvalidParameterValueException("Memory must be specified");
        }
        int memoryMB = (int)(memory / (1024L * 1024L));
        String userdata = null;
        if (request.getInitialization() != null) {
            userdata = request.getInitialization().getCustomScript();
        }
        Pair<ApiConstants.BootType, ApiConstants.BootMode> bootOptions = Vm.Bios.retrieveBootOptions(request.getBios());
        Account owner = getOwnerForInstanceCreation(request);
        Ternary<Long, String, Long> ownerDetails = getOwnerDetailsForInstanceCreation(owner);
        String serviceOfferingUuid = null;
        if (request.getCpuProfile() != null && StringUtils.isNotEmpty(request.getCpuProfile().getId())) {
            serviceOfferingUuid = request.getCpuProfile().getId();
        }
        String templateUuid = null;
        if (request.getTemplate() != null && StringUtils.isNotEmpty(request.getTemplate().getId())) {
            templateUuid = request.getTemplate().getId();
        }
        GuestOS guestOs = getGuestOsForInstance(request);
        Pair<Vm, UserVm> result = createInstance(zone, clusterId, owner, ownerDetails.first(), ownerDetails.second(),
                ownerDetails.third(), name, displayName, serviceOfferingUuid, cpu, memoryMB, templateUuid, guestOs,
                userdata, bootOptions.first(), bootOptions.second(), request);
        saveInstanceAdditionalDetails(request, result.second());
        return result.first();
    }

    @ApiAccess(command = UpdateVMCmd.class)
    public Vm updateInstance(String uuid, Vm request) {
        logger.warn("Received request to update VM with ID {}. No action, returning existing VM data.", uuid);
        return getInstance(uuid, false, false, false, false);
    }

    @ApiAccess(command = DestroyVMCmd.class)
    public VmAction deleteInstance(String uuid, boolean deleteVolumes, boolean async) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        boolean isAdmin = accountService.isRootAdmin(CallContext.current().getCallingAccountId());
        try {
            DestroyVMCmd cmd = isAdmin ? new DestroyVMCmdByAdmin() : new DestroyVMCmd();
            cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.ID, vo.getUuid());
            params.put(ApiConstants.EXPUNGE, Boolean.TRUE.toString());
            if (deleteVolumes) {
                List<String>volumeIds = volumeDao.findByInstance(vo.getId()).stream()
                        .filter(v -> Volume.Type.DATADISK.equals(v.getVolumeType()))
                        .map(VolumeVO::getUuid)
                        .collect(Collectors.toList());
                if (CollectionUtils.isNotEmpty(volumeIds)) {
                    params.put(ApiConstants.VOLUME_IDS, String.join(",", volumeIds));
                }
            }
            if (isAdmin) {
                params.put(ApiConstants.FORCED, Boolean.TRUE.toString());
            }
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for VM deletion");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            return AsyncJobJoinVOToJobConverter.toVmAction(jobVo, userVmJoinDao.findById(vo.getId()), async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to delete VM: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = StartVMCmd.class)
    public VmAction startInstance(String uuid, boolean async) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        try {
            StartVMCmd cmd = new StartVMCmd();
            cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.ID, vo.getUuid());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for VM start");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            return AsyncJobJoinVOToJobConverter.toVmAction(jobVo, userVmJoinDao.findById(vo.getId()), async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to start VM: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = StopVMCmd.class)
    public VmAction stopInstance(String uuid, boolean async) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        try {
            StopVMCmd cmd = new StopVMCmd();
            cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.ID, vo.getUuid());
            params.put(ApiConstants.FORCED, Boolean.TRUE.toString());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for VM stop");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            return AsyncJobJoinVOToJobConverter.toVmAction(jobVo, userVmJoinDao.findById(vo.getId()), async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to stop VM: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = StopVMCmd.class)
    public VmAction shutdownInstance(String uuid, boolean async) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        try {
            StopVMCmd cmd = new StopVMCmd();
            cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.ID, vo.getUuid());
            params.put(ApiConstants.FORCED, Boolean.FALSE.toString());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for VM shutdown");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            return AsyncJobJoinVOToJobConverter.toVmAction(jobVo, userVmJoinDao.findById(vo.getId()), async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to shutdown VM: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = ListTagsCmd.class)
    protected List<Tag> listTagsByInstanceId(final long instanceId) {
        List<ResourceTagVO> tags = resourceTagDao.listByResourceTypeIdAndKeyPrefix(
                ResourceTag.ResourceObjectType.UserVm, instanceId, VM_TAG_KEY);
        return ResourceTagVOToTagConverter.toTags(tags);
    }

    @ApiAccess(command = ListVolumesCmd.class)
    protected List<DiskAttachment> listDiskAttachmentsByInstanceId(final long instanceId) {
        List<VolumeJoinVO> kvmVolumes = volumeJoinDao.listByInstanceId(instanceId);
        return VolumeJoinVOToDiskConverter.toDiskAttachmentList(kvmVolumes, this::getVolumePhysicalSize);
    }

    @ApiAccess(command = ListVolumesCmd.class)
    public List<DiskAttachment> listDiskAttachmentsByInstanceUuid(final String uuid) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return listDiskAttachmentsByInstanceId(vo.getId());
    }

    @ApiAccess(command = ListVolumesCmd.class)
    public List<Disk> listAllDisks(Long offset, Long limit) {
        Filter filter = new Filter(VolumeJoinVO.class, "id", true, offset, limit);
        Pair<List<Long>, String> ownerDetails = getResourceOwnerFilters();
        List<VolumeJoinVO> kvmVolumes = volumeJoinDao.listByZonesHypervisorTypeAndOwners(
                kvmBackupExportService.listCompatibleDataCenterIds(), Hypervisor.HypervisorType.KVM,
                ownerDetails.first(), ownerDetails.second(), filter);
        return VolumeJoinVOToDiskConverter.toDiskList(kvmVolumes, this::getVolumePhysicalSize);
    }

    @ApiAccess(command = ListVolumesCmd.class)
    public Disk getDisk(String uuid) {
        VolumeVO vo = volumeDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Disk with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return VolumeJoinVOToDiskConverter.toDisk(volumeJoinDao.findByUuid(uuid), this::getVolumePhysicalSize);
    }

    protected void assignVolumeToAccount(VolumeVO volumeVO, long accountId) {
        Account account = accountService.getActiveAccountById(accountId);
        if (account == null) {
            throw new InvalidParameterValueException("Account with ID " + accountId + " not found");
        }
        try {
            AssignVolumeCmd cmd = new AssignVolumeCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            cmd.setVolumeId(volumeVO.getId());
            params.put(ApiConstants.VOLUME_ID, volumeVO.getUuid());
            if (Account.Type.PROJECT.equals(account.getType())) {
                Project project = projectManager.findByProjectAccountId(account.getId());
                if (project == null) {
                    throw new InvalidParameterValueException("Project for " + account + " not found");
                }
                cmd.setProjectId(project.getId());
                params.put(ApiConstants.PROJECT_ID, project.getUuid());
            } else {
                cmd.setAccountId(account.getId());
                params.put(ApiConstants.ACCOUNT_ID, account.getUuid());
            }
            cmd.setFullUrlParams(params);
            volumeApiService.assignVolumeToAccount(cmd);
        } catch (ResourceAllocationException | CloudRuntimeException e) {
            logger.error("Failed to assign {} to {}: {}", volumeVO, account, e.getMessage(), e);
        }
    }

    @ApiAccess(command = AttachVolumeCmd.class)
    public DiskAttachment attachInstanceDisk(final String vmUuid, final DiskAttachment request) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        if (request == null || request.getDisk() == null || StringUtils.isEmpty(request.getDisk().getId())) {
            throw new InvalidParameterValueException("Request disk data is empty");
        }
        VolumeVO volumeVO = volumeDao.findByUuid(request.getDisk().getId());
        if (volumeVO == null) {
            throw new InvalidParameterValueException("Disk with ID " + request.getDisk().getId() + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        if (vmVo.getAccountId() != volumeVO.getAccountId()) {
            if (VeeamControlService.InstanceRestoreAssignOwner.value()) {
                assignVolumeToAccount(volumeVO, vmVo.getAccountId());
            } else {
                throw new PermissionDeniedException("Disk with ID " + request.getDisk().getId() +
                        " belongs to a different account and cannot be attached to the VM");
            }
        }
        Long deviceId = null;
        if (Boolean.parseBoolean(request.getBootable()) || Volume.Type.ROOT.equals(volumeVO.getVolumeType())) {
            deviceId = 0L;
        }
        CallContext context = CallContext.current();
        context.setEventDetails("Volume Id: " + volumeVO.getUuid() + " VmId: " + vmVo.getUuid());
        context.setEventResourceType(ApiCommandResourceType.Volume);
        context.setEventResourceId(volumeVO.getId());
        Volume volume = volumeApiService.attachVolumeToVM(vmVo.getId(), volumeVO.getId(), deviceId, true, false);
        processInstanceRestoreConfigIfNeeded(vmVo, volume);
        VolumeJoinVO attachedVolumeVO = volumeJoinDao.findById(volume.getId());
        return VolumeJoinVOToDiskConverter.toDiskAttachment(attachedVolumeVO, this::getVolumePhysicalSize);
    }

    @ApiAccess(command = DetachVolumeCmd.class)
    public void detachInstanceDisk(final String vmUuid, final String volumeUuid) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        if (!VirtualMachine.State.Stopped.equals(vmVo.getState())) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " must be in stopped state to detach disk");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        VolumeVO volumeVO = volumeDao.findByUuid(volumeUuid);
        if (volumeVO == null) {
            throw new InvalidParameterValueException("Volume with ID " + volumeUuid + " not found");
        }
        if (volumeVO.getInstanceId() != vmVo.getId()) {
            throw new InvalidParameterValueException("Volume with ID " + volumeUuid + " is not attached to VM with ID " + vmUuid);
        }
        CallContext context = CallContext.current();
        context.setEventDetails("Volume Id: " + volumeVO.getUuid() + " VmId: " + vmVo.getUuid());
        context.setEventResourceType(ApiCommandResourceType.Volume);
        context.setEventResourceId(volumeVO.getId());
        DetachVolumeCmd cmd = new DetachVolumeCmd();
        ComponentContext.inject(cmd);
        cmd.setId(volumeVO.getId());
        volumeApiService.detachVolumeFromVM(cmd);
    }

    @ApiAccess(command = CreateVolumeCmd.class)
    public Disk createDisk(Disk request) {
        if (request == null) {
            throw new InvalidParameterValueException("Request disk data is empty");
        }
        String name = request.getName();
        if (request.getStorageDomains() == null || CollectionUtils.isEmpty(request.getStorageDomains().getItems()) ||
                request.getStorageDomains().getItems().size() > 1) {
            throw new InvalidParameterValueException("Exactly one storage domain must be specified");
        }
        StorageDomain domain = request.getStorageDomains().getItems().get(0);
        if (domain == null || domain.getId() == null) {
            throw new InvalidParameterValueException("Storage domain ID must be specified");
        }
        StoragePoolVO pool = primaryDataStoreDao.findByUuid(domain.getId());
        if (pool == null) {
            throw new InvalidParameterValueException("Storage domain with ID " + domain.getId() + " not found");
        }
        String sizeStr = request.getProvisionedSize();
        if (StringUtils.isBlank(sizeStr)) {
            throw new InvalidParameterValueException("Provisioned size must be specified");
        }
        long provisionedSizeInGb = getProvisionedSizeInGb(sizeStr);
        Long initialSize = null;
        if (StringUtils.isNotBlank(request.getInitialSize())) {
            try {
                initialSize = Long.parseLong(request.getInitialSize());
            } catch (NumberFormatException ignored) {}
        }
        Account caller = CallContext.current().getCallingAccount();
        DataCenterVO zone = dataCenterDao.findById(pool.getDataCenterId());
        if (zone == null || !Grouping.AllocationState.Enabled.equals(zone.getAllocationState())) {
            throw new InvalidParameterValueException("Datacenter for the specified storage domain is not found or not active");
        }
        Long diskOfferingId = volumeApiService.getCustomDiskOfferingIdForVolumeUpload(caller, zone,
                VeeamControlService.InstanceEncryptVolumes.valueIn(zone.getId()));
        if (diskOfferingId == null) {
            throw new CloudRuntimeException("Failed to find custom offering for disk" + zone.getName());
        }
        return createDisk(caller, pool, name, diskOfferingId, provisionedSizeInGb, initialSize);
    }

    @ApiAccess(command = DestroyVolumeCmd.class)
    public ResourceAction deleteDisk(String uuid, boolean async) {
        VolumeVO vo = volumeDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Disk with ID " + uuid + " not found");
        }
        boolean isAdmin = accountService.isRootAdmin(CallContext.current().getCallingAccountId());
        try {
            DestroyVolumeCmd cmd = isAdmin ? new DestroyVolumeCmdByAdmin() : new DestroyVolumeCmd();
            cmd.setHttpMethod(BaseCmd.HTTPMethod.POST.name());
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.ID, vo.getUuid());
            params.put(ApiConstants.EXPUNGE, Boolean.TRUE.toString());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for disk deletion");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            return AsyncJobJoinVOToJobConverter.toAction(jobVo, async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to delete disk: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = UpdateVolumeCmd.class)
    public Disk updateDisk(String uuid, Disk request) {
        VolumeVO vo = volumeDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Disk with ID " + uuid + " not found");
        }
        logger.warn("Update disk is not implemented, returning disk ID: {} as it is", uuid);
        return getDisk(uuid);
    }

    @ApiAccess(command = UpdateVolumeCmd.class)
    public Disk copyDisk(String uuid) {
        throw new InvalidParameterValueException("Copy Disk with ID " + uuid + " not implemented");
    }

    @ApiAccess(command = UpdateVolumeCmd.class)
    public Disk reduceDisk(String uuid) {
        throw new InvalidParameterValueException("Reduce Disk with ID " + uuid + " not implemented");
    }

    @ApiAccess(command = ListNicsCmd.class)
    public List<Nic> listNicsByInstanceUuid(final String uuid) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return listNicsByInstance(vo.getId(), vo.getUuid());
    }

    @ApiAccess(command = AddNicToVMCmd.class)
    public Nic attachInstanceNic(final String vmUuid, final Nic request) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        if (request == null || request.getVnicProfile() == null || StringUtils.isEmpty(request.getVnicProfile().getId())) {
            throw new InvalidParameterValueException("Request nic data is empty");
        }
        NetworkVO networkVO = networkDao.findByUuid(request.getVnicProfile().getId());
        if (networkVO == null) {
            throw new InvalidParameterValueException("VNic profile " + request.getVnicProfile().getId() + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, networkVO);
        if (vmVo.getAccountId() != networkVO.getAccountId() &&
                networkVO.getAccountId() != Account.ACCOUNT_ID_SYSTEM &&
                VeeamControlService.InstanceRestoreAssignOwner.value() &&
                accountCannotAccessNetwork(networkVO, vmVo.getAccountId())) {
            assignVmToAccount(vmVo, networkVO.getAccountId());
        }
        Map<String, String> details = vmInstanceDetailsDao.listDetailsKeyPairs(
                vmVo.getId(), List.of(RESTORE_CONFIG, WORKER_VM_IP_DETAIL));
        String restoreConfig = details.get(RESTORE_CONFIG);
        Pair<String, String> nicDetails = getValidatedInstanceNicDetails(restoreConfig, networkVO);
        String workerVmIp = details.get(WORKER_VM_IP_DETAIL);
        if (StringUtils.isNotBlank(workerVmIp)) {
            nicDetails = new Pair<>(null, workerVmIp);
            removeInstanceWorkerVmIp(vmVo);
        }
        CallContext context = CallContext.current();
        context.setEventResourceType(ApiCommandResourceType.VirtualMachine);
        context.setEventResourceId(vmVo.getId());
        CallContext.current().setEventDetails("Vm Id: " + vmVo.getUuid() + " Network Id: " + networkVO.getUuid());
        AddNicToVMCmd cmd = new AddNicToVMCmd();
        ComponentContext.inject(cmd);
        cmd.setVmId(vmVo.getId());
        cmd.setNetworkId(networkVO.getId());
        cmd.setMacAddress(nicDetails.first());
        cmd.setIpaddr(nicDetails.second());
        if (request.getMac() != null && StringUtils.isNotBlank(request.getMac().getAddress())) {
            cmd.setMacAddress(request.getMac().getAddress());
        }
        userVmManager.addNicToVirtualMachine(cmd);
        NicVO nic = nicDao.findByInstanceIdAndNetworkIdIncludingRemoved(networkVO.getId(), vmVo.getId());
        if (nic == null) {
            throw new CloudRuntimeException("Failed to attach NIC to VM");
        }
        updateInstanceSecurityGroupsIfNeeded(vmVo, restoreConfig, networkVO);
        return NicVOToNicConverter.toNic(nic, vmUuid, this::getNetworkById);
    }

    @ApiAccess(command = ListNicsCmd.class)
    public Nic getInstanceNic(final String vmUuid, final String nicUuid) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vmVo);
        NicVO nic = getInstanceNicVO(vmVo, nicUuid);
        return NicVOToNicConverter.toNic(nic, vmUuid, this::getNetworkById);
    }

    @ApiAccess(command = RemoveNicFromVMCmd.class)
    public void detachInstanceNic(final String vmUuid, final String nicUuid) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        NicVO nic = getInstanceNicVO(vmVo, nicUuid);
        CallContext context = CallContext.current();
        context.setEventResourceType(ApiCommandResourceType.VirtualMachine);
        context.setEventResourceId(vmVo.getId());
        context.setEventDetails("Vm Id: " + vmVo.getUuid() + " Nic Id: " + nic.getUuid());
        RemoveNicFromVMCmd cmd = new RemoveNicFromVMCmd();
        ComponentContext.inject(cmd);
        cmd.setVmId(vmVo.getId());
        cmd.setNicId(nic.getId());
        try {
            userVmManager.removeNicFromVirtualMachine(cmd);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to remove NIC: " + e.getMessage(), e);
        }
    }

    protected NicVO getInstanceNicVO(final UserVmVO vmVo, final String nicUuid) {
        NicVO nic = nicDao.findByUuid(nicUuid);
        if (nic == null || nic.getInstanceId() != vmVo.getId()) {
            throw new InvalidParameterValueException("NIC with ID " + nicUuid + " not found for VM with ID " + vmVo.getUuid());
        }
        return nic;
    }

    @ApiAccess(command = ListImageTransfersCmd.class)
    public List<ImageTransfer> listAllImageTransfers(Long offset, Long limit) {
        Filter filter = new Filter(ImageTransferVO.class, "id", true, offset, limit);
        Pair<List<Long>, List<Long>> ownerDetails = getResourceOwnerFiltersWithDomainIds();
        List<ImageTransferVO> imageTransfers = imageTransferDao.listByZonesAndOwners(
                kvmBackupExportService.listCompatibleDataCenterIds(), ownerDetails.first(),
                ownerDetails.second(), filter);
        return ImageTransferVOToImageTransferConverter.toImageTransferList(imageTransfers, this::getHostById, this::getVolumeById);
    }

    @ApiAccess(command = ListImageTransfersCmd.class)
    public ImageTransfer getImageTransfer(String uuid) {
        ImageTransferVO vo = imageTransferDao.findByUuidIncludingRemoved(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Image transfer with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return ImageTransferVOToImageTransferConverter.toImageTransfer(vo, this::getHostById, this::getVolumeById);
    }

    @ApiAccess(command = CreateImageTransferCmd.class)
    public ImageTransfer createImageTransfer(ImageTransfer request) {
        if (request == null) {
            throw new InvalidParameterValueException("Request image transfer data is empty");
        }
        if (request.getDisk() == null || StringUtils.isBlank(request.getDisk().getId())) {
            throw new InvalidParameterValueException("Disk ID must be specified");
        }
        VolumeJoinVO volumeVO = volumeJoinDao.findByUuid(request.getDisk().getId());
        if (volumeVO == null) {
            throw new InvalidParameterValueException("Disk with ID " + request.getDisk().getId() + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false,
                volumeVO);
        Direction direction = EnumUtils.getEnum(Direction.class, request.getDirection());
        if (direction == null) {
            throw new InvalidParameterValueException("Invalid or missing direction");
        }
        Format format = EnumUtils.getEnum(Format.class, request.getFormat());
        Long backupId = null;
        if (request.getBackup() != null && StringUtils.isNotBlank(request.getBackup().getId())) {
            BackupVO backupVO = backupDao.findByUuid(request.getBackup().getId());
            if (backupVO == null) {
                throw new InvalidParameterValueException("Backup with ID " + request.getBackup().getId() + " not found");
            }
            backupId = backupVO.getId();
        }
        return createImageTransfer(backupId, volumeVO.getId(), direction, format);
    }

    @ApiAccess(command = FinalizeImageTransferCmd.class)
    public boolean cancelImageTransfer(String uuid) {
        ImageTransferVO vo = imageTransferDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Image transfer with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, vo);
        return kvmBackupExportService.cancelImageTransfer(vo.getId());
    }

    @ApiAccess(command = FinalizeImageTransferCmd.class)
    public boolean finalizeImageTransfer(String uuid) {
        ImageTransferVO vo = imageTransferDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Image transfer with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, vo);
        return kvmBackupExportService.finalizeImageTransfer(vo.getId());
    }

    @ApiAccess(command = ListAsyncJobsCmd.class)
    public List<Job> listPendingJobs() {
        List<Long> jobIds = asyncJobDao.listPendingJobIdsForAccount(CallContext.current().getCallingAccountId());
        List<AsyncJobJoinVO> jobJoinVOs = asyncJobJoinDao.listByIds(jobIds);
        return AsyncJobJoinVOToJobConverter.toJobList(jobJoinVOs);
    }

    @ApiAccess(command = ListAsyncJobsCmd.class)
    public Job getJob(String uuid) {
        final AsyncJobJoinVO vo = asyncJobJoinDao.findByUuidIncludingRemoved(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Job with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return AsyncJobJoinVOToJobConverter.toJob(vo);
    }

    @ApiAccess(command = ListVMSnapshotCmd.class)
    public List<Snapshot> listSnapshotsByInstanceUuid(final String uuid) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        List<VMSnapshotVO> snapshots = vmSnapshotDao.findByVm(vo.getId());
        return VmSnapshotVOToSnapshotConverter.toSnapshotList(snapshots, vo.getUuid());
    }

    @ApiAccess(command = CreateVMSnapshotCmd.class)
    public Snapshot createInstanceSnapshot(final String vmUuid, final Snapshot request) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        try {
            CreateVMSnapshotCmd cmd = new CreateVMSnapshotCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.VIRTUAL_MACHINE_ID, vmVo.getUuid());
            params.put(ApiConstants.VM_SNAPSHOT_DESCRIPTION, request.getDescription());
            params.put(ApiConstants.VM_SNAPSHOT_MEMORY, String.valueOf(Boolean.parseBoolean(request.getPersistMemorystate())));
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            if (result.objectId == null) {
                throw new CloudRuntimeException("No snapshot ID returned");
            }
            VMSnapshotVO vo = vmSnapshotDao.findById(result.objectId);
            if (vo == null) {
                throw new CloudRuntimeException("Snapshot not found");
            }
            return VmSnapshotVOToSnapshotConverter.toSnapshot(vo, vmVo.getUuid());
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to create snapshot: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = ListVMSnapshotCmd.class)
    public Snapshot getSnapshot(String uuid) {
        VMSnapshotVO vo = vmSnapshotDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Snapshot with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        UserVmVO vm = userVmDao.findById(vo.getVmId());
        return VmSnapshotVOToSnapshotConverter.toSnapshot(vo, vm.getUuid());
    }

    public ResourceAction deleteSnapshot(String uuid, boolean async) {
        ResourceAction action = null;
        VMSnapshotVO vo = vmSnapshotDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Snapshot with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vo);
        try {
            DeleteVMSnapshotCmd cmd = new DeleteVMSnapshotCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.VM_SNAPSHOT_ID, vo.getUuid());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for snapshot deletion");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            action = AsyncJobJoinVOToJobConverter.toAction(jobVo, async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to delete snapshot: " + e.getMessage(), e);
        }
        return action;
    }

    @ApiAccess(command = RevertToVMSnapshotCmd.class)
    public ResourceAction revertInstanceToSnapshot(String uuid, boolean async) {
        ResourceAction action = null;
        VMSnapshotVO vo = vmSnapshotDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Snapshot with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vo);
        try {
            RevertToVMSnapshotCmd cmd = new RevertToVMSnapshotCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.VM_SNAPSHOT_ID, vo.getUuid());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            AsyncJobJoinVO jobVo = asyncJobJoinDao.findById(result.jobId);
            if (jobVo == null) {
                throw new CloudRuntimeException("Failed to find job for snapshot revert");
            }
            if (!async) {
                waitForJobCompletion(jobVo);
            }
            action = AsyncJobJoinVOToJobConverter.toAction(jobVo, async);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to revert to snapshot: " + e.getMessage(), e);
        }
        return action;
    }

    @ApiAccess(command = ListBackupsCmd.class)
    public List<Backup> listBackupsByInstanceUuid(final String uuid) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        List<BackupVO> backups = backupDao.searchByVmIds(List.of(vo.getId()));
        return BackupVOToBackupConverter.toBackupList(backups, id -> vo, this::getHostById);
    }

    protected void validateInstanceStorage(UserVmVO vm) {
        List<VolumeVO> volumes = volumeDao.findUsableVolumesForInstance(vm.getId());
        List<Long> storageIds = volumes.stream().map(VolumeVO::getPoolId).distinct().collect(Collectors.toList());
        List<StoragePoolVO> pools = primaryDataStoreDao.listByIds(storageIds);
        pools.stream().filter(p -> !SUPPORTED_STORAGE_TYPES.contains(p.getPoolType()))
                .findAny().ifPresent(p -> {
                    throw new InvalidParameterValueException("VM is using storage pool " + p.getName() +
                            " of type " + p.getPoolType() +
                            " which is not supported for backup operations");
                });
    }

    @ApiAccess(command = StartBackupCmd.class)
    public Backup createInstanceBackup(final String vmUuid, final Backup request) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        validateInstanceBackupConditions(vmVo);
        validateInstanceStorage(vmVo);
        try {
            StartBackupCmd cmd = new StartBackupCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.VIRTUAL_MACHINE_ID, vmVo.getUuid());
            params.put(ApiConstants.NAME, request.getName());
            params.put(ApiConstants.DESCRIPTION, request.getDescription());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            if (result == null || result.objectId == null) {
                throw new CloudRuntimeException("Unexpected backup ID returned");
            }
            BackupVO vo = backupDao.findById(result.objectId);
            if (vo == null) {
                throw new CloudRuntimeException("Backup not found");
            }
            return BackupVOToBackupConverter.toBackup(vo, id -> vmVo, this::getHostById, this::getBackupDisks);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to create backup: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = ListBackupsCmd.class)
    public Backup getBackup(String uuid) {
        BackupVO vo = backupDao.findByUuidIncludingRemoved(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("Backup with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        return BackupVOToBackupConverter.toBackup(vo, id -> userVmDao.findById(id), this::getHostById,
                this::getBackupDisks);
    }

    @ApiAccess(command = ListBackupsCmd.class)
    public List<Disk> listDisksByBackupUuid(final String uuid) {
        throw new InvalidParameterValueException("List Backup Disks with ID " + uuid + " not implemented");
        // This won't be feasible with current structure
    }

    @ApiAccess(command = FinalizeBackupCmd.class)
    public Backup finalizeBackup(final String vmUuid, final String backupUuid) {
        UserVmVO vm = userVmDao.findByUuid(vmUuid);
        if (vm == null) {
            throw new InvalidParameterValueException("Instance with ID " + vmUuid + " not found");
        }
        BackupVO backup = backupDao.findByUuid(backupUuid);
        if (backup == null) {
            throw new InvalidParameterValueException("Backup with ID " + backupUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, backup);
        try {
            FinalizeBackupCmd cmd = new FinalizeBackupCmd();
            ComponentContext.inject(cmd);
            Map<String, String> params = new HashMap<>();
            params.put(ApiConstants.VIRTUAL_MACHINE_ID, vm.getUuid());
            params.put(ApiConstants.ID, backup.getUuid());
            ApiServerService.AsyncCmdResult result = processAsyncCmdWithContext(cmd, params);
            if (result == null) {
                throw new CloudRuntimeException("Failed to finalize backup");
            }
            backup = backupDao.findByIdIncludingRemoved(backup.getId());
            return BackupVOToBackupConverter.toBackup(backup, id -> vm, this::getHostById, this::getBackupDisks);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to finalize backup: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = ListBackupsCmd.class)
    protected List<Disk> getBackupDisks(final BackupVO backup) {
        List<org.apache.cloudstack.backup.Backup.VolumeInfo> volumeInfos = backup.getBackedUpVolumes();
        if (CollectionUtils.isEmpty(volumeInfos)) {
            return Collections.emptyList();
        }
        return VolumeJoinVOToDiskConverter.toDiskListFromVolumeInfos(volumeInfos);
    }

    @ApiAccess(command = ListVmCheckpointsCmd.class)
    public List<Checkpoint> listCheckpointsByInstanceUuid(final String uuid) {
        UserVmVO vo = userVmDao.findByUuid(uuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + uuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), null, false, vo);
        Map<String, String> details = vmInstanceDetailsDao.listDetailsKeyPairs(vo.getId());
        Checkpoint checkpoint = UserVmVOToCheckpointConverter.toCheckpoint(
                details.get(VmDetailConstants.ACTIVE_CHECKPOINT_ID),
                details.get(VmDetailConstants.ACTIVE_CHECKPOINT_CREATE_TIME));
        if (checkpoint == null) {
            return Collections.emptyList();
        }
        return List.of(checkpoint);
    }

    @ApiAccess(command = DeleteVmCheckpointCmd.class)
    public void deleteCheckpoint(String vmUuid, String checkpointId) {
        UserVmVO vo = userVmDao.findByUuid(vmUuid);
        if (vo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, vo);
        Map<String, String> details = vmInstanceDetailsDao.listDetailsKeyPairs(vo.getId());
        if (!Objects.equals(details.get(VmDetailConstants.ACTIVE_CHECKPOINT_ID), checkpointId)) {
            logger.warn("Checkpoint ID {} does not match active checkpoint for VM {}", checkpointId, vmUuid);
            return;
        }
        try {
            DeleteVmCheckpointCmd cmd = new DeleteVmCheckpointCmd();
            ComponentContext.inject(cmd);
            cmd.setVmId(vo.getId());
            cmd.setCheckpointId(checkpointId);
            kvmBackupExportService.deleteVmCheckpoint(cmd);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to delete checkpoint: " + e.getMessage(), e);
        }
    }

    @ApiAccess(command = ListTagsCmd.class)
    public List<Tag> listAllTags(final Long offset, final Long limit) {
        List<Tag> tags = new ArrayList<>(getDummyTags().values());
        Filter filter = new Filter(ResourceTagVO.class, "id", true, offset, limit);
        Pair<List<Long>, List<Long>> ownerDetails = getResourceOwnerFiltersWithDomainIds();
        List<String> vmResourceTags = resourceTagDao.listByResourceTypeKeyPrefixAndOwners(
                ResourceTag.ResourceObjectType.UserVm, VM_TAG_KEY, ownerDetails.first(), ownerDetails.second(), filter);
        if (CollectionUtils.isNotEmpty(vmResourceTags)) {
            tags.addAll(ResourceTagVOToTagConverter.toTagsFromValues(vmResourceTags));
        }
        return tags;
    }

    @ApiAccess(command = ListTagsCmd.class)
    public Tag getTag(String uuid) {
        if (BaseDto.ZERO_UUID.equals(uuid)) {
            return ResourceTagVOToTagConverter.getRootTag();
        }
        Tag tag = getDummyTags().get(uuid);
        if (tag == null) {
            ResourceTagVO resourceTagVO = resourceTagDao.findByResourceTypeKeyPrefixAndValue(
                    ResourceTag.ResourceObjectType.UserVm, VM_TAG_KEY, uuid);
            accountService.checkAccess(CallContext.current().getCallingAccount(), null, false,
                    resourceTagVO);
            if (resourceTagVO != null) {
                tag = ResourceTagVOToTagConverter.toTag(resourceTagVO);
            }
        }
        if (tag == null) {
            throw new InvalidParameterValueException("Tag with ID " + uuid + " not found");
        }
        return tag;
    }

    @ApiAccess(command = CreateTagsCmd.class)
    public Tag createInstanceTag(final String vmUuid, final Tag request) {
        UserVmVO vmVo = userVmDao.findByUuid(vmUuid);
        if (vmVo == null) {
            throw new InvalidParameterValueException("VM with ID " + vmUuid + " not found");
        }
        accountService.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry,
                false, vmVo);
        Map<String, String> tags = new HashMap<>();
        String name = request.getId();
        tags.put(String.format( "%s%s", VM_TAG_KEY, UuidUtils.first(UUID.randomUUID().toString())), name);
        try {
            List<ResourceTag> resourceTags = taggedResourceService.createTags(Collections.singletonList(vmUuid),
                    ResourceTag.ResourceObjectType.UserVm, tags, null);
            ResourceTagVO tag = null;
            if (CollectionUtils.isNotEmpty(resourceTags)) {
                tag = resourceTagDao.findById(resourceTags.get(0).getId());
            }
            if (tag == null) {
                throw new CloudRuntimeException("Unknown error");
            }
            return ResourceTagVOToTagConverter.toTag(tag);
        } catch (Exception e) {
            throw new CloudRuntimeException(String.format("Failed to create tag for %s: %s", name, e.getMessage()), e);
        }
    }
}
