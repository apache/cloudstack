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

package org.apache.cloudstack.vm.bootgroup;

import java.util.List;

import javax.inject.Inject;

import org.apache.commons.collections.CollectionUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Component;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.as.dao.AutoScaleVmGroupVmMapDao;
import com.cloud.storage.Storage;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.vm.InstanceGroupVMMapVO;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.dao.InstanceBootGroupDao;
import com.cloud.vm.dao.InstanceBootGroupMemberDao;
import com.cloud.vm.dao.InstanceBootGroupReadinessCheckResultDao;
import com.cloud.vm.dao.InstanceBootGroupReadinessRuleDao;
import com.cloud.vm.dao.InstanceBootGroupReadinessRuleDetailsDao;
import com.cloud.vm.dao.InstanceGroupVMMapDao;
import com.cloud.vm.dao.UserVmDao;

/**
 * Eligibility guard shared by the two places a VM can end up governed by a boot group: joining a
 * plain Instance Group ({@code UserVmManagerImpl.addInstanceToGroup}) and being added directly to a
 * boot group ({@code InstanceBootGroupApiServiceImpl.addMemberToInstanceBootGroup}). Kept as its own
 * leaf component (no dependency on UserVmService/UserVmManager) so UserVmManagerImpl can depend on it
 * without a circular Spring bean dependency back through InstanceBootGroupApiServiceImpl/Manager,
 * which themselves depend on UserVmService.
 */
@Component
public class InstanceBootGroupMembershipGuard {

    protected Logger logger = LogManager.getLogger(getClass());

    @Inject
    private UserVmDao userVmDao;

    @Inject
    private VMTemplateDao templateDao;

    @Inject
    private AutoScaleVmGroupVmMapDao autoScaleVmGroupVmMapDao;

    @Inject
    private InstanceBootGroupMemberDao instanceBootGroupMemberDao;

    @Inject
    private InstanceBootGroupDao instanceBootGroupDao;

    @Inject
    private InstanceGroupVMMapDao instanceGroupVMMapDao;

    @Inject
    private InstanceBootGroupReadinessRuleDao instanceBootGroupReadinessRuleDao;

    @Inject
    private InstanceBootGroupReadinessRuleDetailsDao instanceBootGroupReadinessRuleDetailsDao;

    @Inject
    private InstanceBootGroupReadinessCheckResultDao instanceBootGroupReadinessCheckResultDao;

    /**
     * Rejects a VM that is a VNF appliance, currently in any AutoScale VM group, or already an
     * independent boot-group member. Used whenever a VM is being assigned to a group — a plain
     * Instance Group ({@code UserVmManagerImpl.addInstanceToGroup}) or directly to a boot group
     * ({@code InstanceBootGroupApiServiceImpl.addMemberToInstanceBootGroup}) — regardless of whether
     * that assignment has anything to do with boot groups. Does NOT look at the VM's current Instance
     * Group membership: a VM already governed by a boot group via its current group is free to move
     * to an unrelated plain group (or be removed from its group) without issue, since boot group
     * orchestration resolves a group's VMs dynamically rather than caching them. Callers that need to
     * reject a VM becoming a DIRECT boot-group member while still indirectly governed via a group
     * should additionally call {@link #validateVmNotIndirectlyBootGroupManaged(long)}.
     */
    public void validateVmEligibleForGroupMembership(long vmId) {
        UserVmVO vm = userVmDao.findById(vmId);
        if (vm == null) {
            throw new InvalidParameterValueException("Unable to find a VM with ID: " + vmId);
        }

        VMTemplateVO template = templateDao.findByIdIncludingRemoved(vm.getTemplateId());
        if (template != null && Storage.TemplateType.VNF.equals(template.getTemplateType())) {
            throw new InvalidParameterValueException(String.format(
                    "VM %s is a VNF appliance and cannot be added to an instance group or boot group", vm));
        }

        if (UserVmManager.CKS_NODE.equals(vm.getUserVmType())) {
            throw new InvalidParameterValueException(String.format(
                    "VM %s is a CKS cluster node and cannot be added to an instance group or boot group", vm));
        }

        if (CollectionUtils.isNotEmpty(autoScaleVmGroupVmMapDao.listByVm(vmId))) {
            throw new InvalidParameterValueException(String.format(
                    "VM %s is part of an AutoScale VM group and cannot be added to an instance group or boot group", vm));
        }

        if (instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.VirtualMachine, vmId) != null) {
            throw new InvalidParameterValueException(String.format(
                    "VM %s is already an independent member of an instance boot group", vm));
        }
    }

    /**
     * Rejects a VM that is currently in an Instance Group that is itself already a boot-group
     * member — called in addition to {@link #validateVmEligibleForGroupMembership(long)} only where
     * that indirect governance would actually conflict: becoming a second, direct boot-group member,
     * or an Instance Group's own members being checked before that Instance Group itself becomes a
     * boot-group member.
     */
    public void validateVmNotIndirectlyBootGroupManaged(long vmId) {
        UserVmVO vm = userVmDao.findById(vmId);
        if (vm == null) {
            throw new InvalidParameterValueException("Unable to find a VM with ID: " + vmId);
        }

        for (InstanceGroupVMMapVO mapping : instanceGroupVMMapDao.listByInstanceId(vmId)) {
            if (instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, mapping.getGroupId()) != null) {
                throw new InvalidParameterValueException(String.format(
                        "VM %s is currently in an instance group that is already a member of an instance boot group", vm));
            }
        }
    }

    /**
     * Rejects destroying a VM that is a direct boot-group member, or that has its own readiness
     * rule(s) registered in a boot group via an Instance Group it belongs to — either would
     * otherwise leave boot-group configuration referencing a VM that no longer exists. Being in an
     * Instance Group that is itself a boot-group member is NOT, on its own, a reason to block: boot
     * group orchestration resolves an Instance Group's VMs dynamically (via
     * {@code instanceGroupVMMapDao}) at start/stop time, so a VM leaving the group via destroy is no
     * different from any other Instance Group membership change.
     */
    public void validateVmNotInBootGroup(UserVmVO vm) {
        if (instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.VirtualMachine, vm.getId()) != null) {
            throw new InvalidParameterValueException(String.format(
                    "Instance %s is a member of an Instance Boot Group and cannot be destroyed; " +
                            "remove it from the boot group first", vm.getDisplayName()));
        }

        for (InstanceGroupVMMapVO mapping : instanceGroupVMMapDao.listByInstanceId(vm.getId())) {
            InstanceBootGroupMemberVO groupMember = instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, mapping.getGroupId());
            if (groupMember == null) {
                continue;
            }
            if (!instanceBootGroupReadinessRuleDao.listByItem(groupMember.getBootGroupId(), InstanceBootGroupMember.MemberType.VirtualMachine, vm.getId()).isEmpty()) {
                throw new InvalidParameterValueException(String.format(
                        "Instance %s has its own readiness rule(s) in an Instance Boot Group and cannot be destroyed; "
                                + "remove the readiness rule(s) first", vm.getDisplayName()));
            }
        }
    }

    /**
     * Rejects an Instance Group for boot-group membership if any VM currently in it fails
     * {@link #validateVmEligibleForGroupMembership(long)} or is already indirectly governed by
     * another boot group via some other Instance Group.
     */
    public void validateInstanceGroupEligibleForBootGroupMembership(long instanceGroupId) {
        List<InstanceGroupVMMapVO> members = instanceGroupVMMapDao.listByGroupId(instanceGroupId);
        for (InstanceGroupVMMapVO member : members) {
            validateVmEligibleForGroupMembership(member.getInstanceId());
            validateVmNotIndirectlyBootGroupManaged(member.getInstanceId());
        }
    }

    /**
     * Bounds how many times {@link #removeInstanceGroupBootGroupMembershipIfPresent} will retarget
     * its lock after finding the membership moved to a different boot group mid-wait, before giving
     * up on matching the lock and just cascading unprotected (see that method's own comment on why
     * it can never simply give up on the cascade itself).
     */
    private static final int MAX_LOCK_RETARGET_ATTEMPTS = 3;

    /**
     * Removes the boot-group membership row for an Instance Group being deleted, if any, so the
     * delete doesn't leave a stale member pointing at a group that no longer exists. Cascades
     * silently rather than blocking the delete, since {@code UserVmManagerImpl.deleteVmGroup} is
     * also invoked during account cleanup, where a hard failure here would be worse than the group
     * simply dropping out of its boot group.
     */
    public void removeInstanceGroupBootGroupMembershipIfPresent(long instanceGroupId) {
        InstanceBootGroupMemberVO member = instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, instanceGroupId);
        if (member == null) {
            return;
        }
        long targetBootGroupId = member.getBootGroupId();
        for (int attempt = 0; attempt < MAX_LOCK_RETARGET_ATTEMPTS; attempt++) {
            Long movedToBootGroupId = cascadeUnderLockIfStillTargeted(instanceGroupId, targetBootGroupId);
            if (movedToBootGroupId == null) {
                return;
            }
            // The membership moved to a different boot group while we held/waited on the old one's
            // lock -- retry against the one it actually belongs to now instead of leaving that
            // group's rows unprotected by a lock we never held for it.
            targetBootGroupId = movedToBootGroupId;
        }
        // The membership kept moving faster than we could retarget -- cascade against whatever it
        // currently is, unprotected, rather than leaving it orphaned forever (see the comment on
        // cascadeUnderLockIfStillTargeted for why this can never simply give up instead).
        InstanceBootGroupMemberVO finalMember = instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, instanceGroupId);
        if (finalMember != null) {
            cascadeInstanceGroupBootGroupMembership(finalMember, instanceGroupId);
        }
    }

    /**
     * Acquires {@code targetBootGroupId}'s lock (best-effort -- see the caller's comment on why a
     * failed acquisition still falls through to the cascade rather than skipping or failing it),
     * then re-reads the membership under that lock. If it still belongs to {@code targetBootGroupId},
     * cascades it and returns {@code null}. If it has since moved to a different boot group, releases
     * this lock and returns that boot group's id instead of cascading, since running the cascade here
     * would delete that other, unlocked boot group's rows out from under a possible active
     * orchestration of it.
     */
    private Long cascadeUnderLockIfStillTargeted(long instanceGroupId, long targetBootGroupId) {
        // Without this lock, a concurrent start/stop/reboot can read these rules mid-wait and see
        // the still-running VMs with none, incorrectly releasing the tier. Best-effort only: the
        // orchestration lock is held for an entire multi-tier run (minutes, sometimes tens of
        // minutes), so no bounded wait here reliably outlasts it, and this call has no safe way to
        // fail instead -- it also runs during account cleanup (AccountManagerImpl.cleanupAccount),
        // which has no try/catch around it and would abort the rest of that account's cleanup if
        // this threw. So the cascade always runs regardless of whether the lock was acquired: an
        // orphaned member/rule row pointing at a deleted group is a correctness bug nothing would
        // ever clean up afterward, which is worse than this narrow, pre-existing read race.
        InstanceBootGroupVO locked = instanceBootGroupDao.acquireInLockTable(targetBootGroupId, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS);
        if (locked == null) {
            logger.warn("Proceeding with boot-group membership cascade for instance group {} without its lock on boot group {}, because it is busy with another operation",
                    instanceGroupId, targetBootGroupId);
        }
        try {
            // Re-read rather than reuse the row the caller already had: a concurrent request can
            // remove this instance group's membership (or re-add it under a different boot group)
            // during the lock wait, and acting on the stale row would cascade against the wrong boot
            // group, leaving the current membership's own rows orphaned instead.
            InstanceBootGroupMemberVO currentMember = instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, instanceGroupId);
            if (currentMember == null) {
                return null;
            }
            if (currentMember.getBootGroupId() != targetBootGroupId) {
                return currentMember.getBootGroupId();
            }
            cascadeInstanceGroupBootGroupMembership(currentMember, instanceGroupId);
            return null;
        } finally {
            if (locked != null) {
                instanceBootGroupDao.releaseFromLockTable(targetBootGroupId);
            }
        }
    }

    private void cascadeInstanceGroupBootGroupMembership(InstanceBootGroupMemberVO member, long instanceGroupId) {
        for (InstanceBootGroupReadinessRuleVO rule : instanceBootGroupReadinessRuleDao.listByItem(
                member.getBootGroupId(), InstanceBootGroupMember.MemberType.InstanceGroup, instanceGroupId)) {
            cascadeDeleteReadinessRule(rule);
        }
        // A child VM can also carry its own direct VM-targeted rule (legitimate per
        // validateItemBelongsToBootGroup); without this it would be orphaned, since the loop
        // above only covers rules attached to the InstanceGroup item itself. Caller must resolve
        // these members before expunging the group_vm_map rows this id depends on.
        for (InstanceGroupVMMapVO mapping : instanceGroupVMMapDao.listByGroupId(instanceGroupId)) {
            for (InstanceBootGroupReadinessRuleVO rule : instanceBootGroupReadinessRuleDao.listByItem(
                    member.getBootGroupId(), InstanceBootGroupMember.MemberType.VirtualMachine, mapping.getInstanceId())) {
                cascadeDeleteReadinessRule(rule);
            }
        }
        instanceBootGroupMemberDao.expunge(member.getId());
    }

    private void cascadeDeleteReadinessRule(InstanceBootGroupReadinessRuleVO rule) {
        instanceBootGroupReadinessRuleDetailsDao.removeDetails(rule.getId());
        instanceBootGroupReadinessCheckResultDao.deleteByRuleId(rule.getId());
        instanceBootGroupReadinessRuleDao.remove(rule.getId());
    }
}
