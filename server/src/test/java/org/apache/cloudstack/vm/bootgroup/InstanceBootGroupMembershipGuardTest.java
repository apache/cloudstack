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

import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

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

@RunWith(MockitoJUnitRunner.class)
public class InstanceBootGroupMembershipGuardTest {

    private static final long VM_ID = 100L;
    private static final long TEMPLATE_ID = 200L;
    private static final long FIRST_GROUP_ID = 10L;
    private static final long SECOND_GROUP_ID = 20L;
    private static final long BOOT_GROUP_ID = 1000L;

    @InjectMocks
    InstanceBootGroupMembershipGuard guard;

    @Mock
    UserVmDao userVmDao;

    @Mock
    VMTemplateDao templateDao;

    @Mock
    AutoScaleVmGroupVmMapDao autoScaleVmGroupVmMapDao;

    @Mock
    InstanceBootGroupMemberDao instanceBootGroupMemberDao;

    @Mock
    InstanceBootGroupDao instanceBootGroupDao;

    @Mock
    InstanceGroupVMMapDao instanceGroupVMMapDao;

    @Mock
    InstanceBootGroupReadinessRuleDao instanceBootGroupReadinessRuleDao;

    @Mock
    InstanceBootGroupReadinessRuleDetailsDao instanceBootGroupReadinessRuleDetailsDao;

    @Mock
    InstanceBootGroupReadinessCheckResultDao instanceBootGroupReadinessCheckResultDao;

    @Mock
    UserVmVO vm;

    @Before
    public void setUp() {
        when(userVmDao.findById(VM_ID)).thenReturn(vm);
        when(vm.getTemplateId()).thenReturn(TEMPLATE_ID);
        when(templateDao.findByIdIncludingRemoved(TEMPLATE_ID)).thenReturn(null);
        when(autoScaleVmGroupVmMapDao.listByVm(VM_ID)).thenReturn(Collections.emptyList());
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID)).thenReturn(null);
        when(instanceBootGroupDao.acquireInLockTable(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(mock(InstanceBootGroupVO.class));
    }

    @Test
    public void testVmNotFoundThrows() {
        when(userVmDao.findById(VM_ID)).thenReturn(null);
        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmEligibleForGroupMembership(VM_ID));
    }

    @Test
    public void testVnfTemplateThrows() {
        VMTemplateVO template = mock(VMTemplateVO.class);
        when(template.getTemplateType()).thenReturn(Storage.TemplateType.VNF);
        when(templateDao.findByIdIncludingRemoved(TEMPLATE_ID)).thenReturn(template);

        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmEligibleForGroupMembership(VM_ID));
    }

    @Test
    public void testCksNodeThrows() {
        when(vm.getUserVmType()).thenReturn(UserVmManager.CKS_NODE);
        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmEligibleForGroupMembership(VM_ID));
    }

    @Test
    public void testInAutoScaleGroupThrows() {
        when(autoScaleVmGroupVmMapDao.listByVm(VM_ID)).thenReturn(Collections.singletonList(mock(com.cloud.network.as.AutoScaleVmGroupVmMapVO.class)));
        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmEligibleForGroupMembership(VM_ID));
    }

    @Test
    public void testAlreadyIndependentBootGroupMemberThrows() {
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID))
                .thenReturn(mock(InstanceBootGroupMemberVO.class));
        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmEligibleForGroupMembership(VM_ID));
    }

    @Test
    public void testEligibleForGroupMembershipIgnoresCurrentInstanceGroupBootGroupStatus() {
        // validateVmEligibleForGroupMembership no longer looks at the VM's CURRENT instance group
        // membership at all (that's validateVmNotIndirectlyBootGroupManaged's job), so it must pass
        // even when instanceGroupVMMapDao/instanceBootGroupMemberDao are never stubbed to return
        // anything for the VM's groups.
        guard.validateVmEligibleForGroupMembership(VM_ID);
        org.mockito.Mockito.verifyNoInteractions(instanceGroupVMMapDao);
    }

    // ---------------------------------------------------------------- validateVmNotIndirectlyBootGroupManaged

    @Test
    public void testIndirectlyManagedVmNotFoundThrows() {
        when(userVmDao.findById(VM_ID)).thenReturn(null);
        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmNotIndirectlyBootGroupManaged(VM_ID));
    }

    @Test
    public void testNoInstanceGroupMappingsPasses() {
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.emptyList());
        guard.validateVmNotIndirectlyBootGroupManaged(VM_ID);
    }

    @Test
    public void testFirstInstanceGroupIsBootGroupMemberThrows() {
        InstanceGroupVMMapVO firstMapping = mock(InstanceGroupVMMapVO.class);
        when(firstMapping.getGroupId()).thenReturn(FIRST_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.singletonList(firstMapping));
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(mock(InstanceBootGroupMemberVO.class));

        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmNotIndirectlyBootGroupManaged(VM_ID));
    }

    /**
     * Regression test: a VM can belong to more than one Instance Group (instance_group_vm_map has no
     * one-group-per-VM constraint), so a disqualifying group must not be missed just because it isn't
     * the first mapping returned.
     */
    @Test
    public void testSecondInstanceGroupIsBootGroupMemberThrows() {
        InstanceGroupVMMapVO firstMapping = mock(InstanceGroupVMMapVO.class);
        when(firstMapping.getGroupId()).thenReturn(FIRST_GROUP_ID);
        InstanceGroupVMMapVO secondMapping = mock(InstanceGroupVMMapVO.class);
        when(secondMapping.getGroupId()).thenReturn(SECOND_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Arrays.asList(firstMapping, secondMapping));

        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID)).thenReturn(null);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, SECOND_GROUP_ID))
                .thenReturn(mock(InstanceBootGroupMemberVO.class));

        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmNotIndirectlyBootGroupManaged(VM_ID));
    }

    @Test
    public void testMultipleInstanceGroupsNoneDisqualifyingPasses() {
        InstanceGroupVMMapVO firstMapping = mock(InstanceGroupVMMapVO.class);
        when(firstMapping.getGroupId()).thenReturn(FIRST_GROUP_ID);
        InstanceGroupVMMapVO secondMapping = mock(InstanceGroupVMMapVO.class);
        when(secondMapping.getGroupId()).thenReturn(SECOND_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Arrays.asList(firstMapping, secondMapping));

        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID)).thenReturn(null);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, SECOND_GROUP_ID)).thenReturn(null);

        guard.validateVmNotIndirectlyBootGroupManaged(VM_ID);
    }

    // ---------------------------------------------------------------- validateInstanceGroupEligibleForBootGroupMembership

    @Test
    public void testInstanceGroupEligibleWhenNoMembersDisqualified() {
        InstanceGroupVMMapVO member = mock(InstanceGroupVMMapVO.class);
        when(member.getInstanceId()).thenReturn(VM_ID);
        when(instanceGroupVMMapDao.listByGroupId(FIRST_GROUP_ID)).thenReturn(Collections.singletonList(member));
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.emptyList());

        guard.validateInstanceGroupEligibleForBootGroupMembership(FIRST_GROUP_ID);
    }

    /**
     * A member VM already indirectly governed via some OTHER Instance Group (one that's already a
     * boot-group member) must disqualify the whole group, not just the VNF/CKS/AutoScale checks.
     */
    @Test
    public void testInstanceGroupNotEligibleWhenMemberAlreadyIndirectlyManaged() {
        InstanceGroupVMMapVO member = mock(InstanceGroupVMMapVO.class);
        when(member.getInstanceId()).thenReturn(VM_ID);
        when(instanceGroupVMMapDao.listByGroupId(FIRST_GROUP_ID)).thenReturn(Collections.singletonList(member));

        InstanceGroupVMMapVO otherMapping = mock(InstanceGroupVMMapVO.class);
        when(otherMapping.getGroupId()).thenReturn(SECOND_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.singletonList(otherMapping));
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, SECOND_GROUP_ID))
                .thenReturn(mock(InstanceBootGroupMemberVO.class));

        assertThrows(InvalidParameterValueException.class, () -> guard.validateInstanceGroupEligibleForBootGroupMembership(FIRST_GROUP_ID));
    }

    // ---------------------------------------------------------------- validateVmNotInBootGroup

    @Test
    public void testValidateVmNotInBootGroupDirectMemberThrows() {
        when(vm.getId()).thenReturn(VM_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID))
                .thenReturn(mock(InstanceBootGroupMemberVO.class));

        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmNotInBootGroup(vm));
    }

    @Test
    public void testValidateVmNotInBootGroupInInstanceGroupMemberWithOwnRuleThrows() {
        when(vm.getId()).thenReturn(VM_ID);
        InstanceGroupVMMapVO mapping = mock(InstanceGroupVMMapVO.class);
        when(mapping.getGroupId()).thenReturn(FIRST_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.singletonList(mapping));
        InstanceBootGroupMemberVO groupMember = mock(InstanceBootGroupMemberVO.class);
        when(groupMember.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(groupMember);
        when(instanceBootGroupReadinessRuleDao.listByItem(BOOT_GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID))
                .thenReturn(Collections.singletonList(mock(InstanceBootGroupReadinessRuleVO.class)));

        assertThrows(InvalidParameterValueException.class, () -> guard.validateVmNotInBootGroup(vm));
    }

    /**
     * Being in an Instance Group that is itself a boot-group member is NOT, on its own, a reason to
     * block destroy — boot group orchestration resolves the group's VMs dynamically, so only a VM
     * with its own readiness rule(s) registered in the boot group is actually at risk of going stale.
     */
    @Test
    public void testValidateVmNotInBootGroupInInstanceGroupMemberWithoutOwnRulePasses() {
        when(vm.getId()).thenReturn(VM_ID);
        InstanceGroupVMMapVO mapping = mock(InstanceGroupVMMapVO.class);
        when(mapping.getGroupId()).thenReturn(FIRST_GROUP_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.singletonList(mapping));
        InstanceBootGroupMemberVO groupMember = mock(InstanceBootGroupMemberVO.class);
        when(groupMember.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(groupMember);
        when(instanceBootGroupReadinessRuleDao.listByItem(BOOT_GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID))
                .thenReturn(Collections.emptyList());

        guard.validateVmNotInBootGroup(vm);
    }

    @Test
    public void testValidateVmNotInBootGroupNotAMemberPasses() {
        when(vm.getId()).thenReturn(VM_ID);
        when(instanceGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.emptyList());

        guard.validateVmNotInBootGroup(vm);
    }

    // ---------------------------------------------------------------- removeInstanceGroupBootGroupMembershipIfPresent

    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentExpungesExistingMember() {
        InstanceBootGroupMemberVO member = mock(InstanceBootGroupMemberVO.class);
        when(member.getId()).thenReturn(999L);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(member);

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupMemberDao).expunge(999L);
    }

    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentAlsoDeletesItsReadinessRules() {
        InstanceBootGroupMemberVO member = mock(InstanceBootGroupMemberVO.class);
        when(member.getId()).thenReturn(999L);
        when(member.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(member);
        InstanceBootGroupReadinessRuleVO rule = mock(InstanceBootGroupReadinessRuleVO.class);
        when(rule.getId()).thenReturn(500L);
        when(instanceBootGroupReadinessRuleDao.listByItem(BOOT_GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(Collections.singletonList(rule));

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupReadinessRuleDao).remove(500L);
        org.mockito.Mockito.verify(instanceBootGroupMemberDao).expunge(999L);
    }

    /**
     * A child VM of the InstanceGroup can carry its own direct VM-targeted rule (legitimate per
     * validateItemBelongsToBootGroup); removing the group's boot-group membership must also delete
     * that rule, or it's orphaned -- invisible to any future listing, yet never cleaned up.
     */
    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentAlsoDeletesAChildVmsOwnReadinessRule() {
        InstanceBootGroupMemberVO member = mock(InstanceBootGroupMemberVO.class);
        when(member.getId()).thenReturn(999L);
        when(member.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(member);
        long childVmId = 777L;
        when(instanceGroupVMMapDao.listByGroupId(FIRST_GROUP_ID))
                .thenReturn(Collections.singletonList(new com.cloud.vm.InstanceGroupVMMapVO(FIRST_GROUP_ID, childVmId)));
        InstanceBootGroupReadinessRuleVO childVmRule = mock(InstanceBootGroupReadinessRuleVO.class);
        when(childVmRule.getId()).thenReturn(600L);
        when(instanceBootGroupReadinessRuleDao.listByItem(BOOT_GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, childVmId))
                .thenReturn(Collections.singletonList(childVmRule));

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupReadinessRuleDao).remove(600L);
    }

    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentNoOpWhenNotAMember() {
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(null);

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupMemberDao, org.mockito.Mockito.never()).expunge(org.mockito.ArgumentMatchers.anyLong());
    }

    /**
     * If the boot group is busy (e.g. an orchestration run holds its lock), the whole deletion must
     * be rejected rather than cascading unprotected -- that would let a concurrent start/stop/reboot
     * read these rules mid-wait and see the still-running VMs with none, incorrectly releasing the
     * tier. Both callers (the API entry point and AccountManagerImpl's per-group cleanup loop)
     * handle this exception without aborting unrelated work.
     */
    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentRejectsWhenLockBusy() {
        InstanceBootGroupMemberVO member = mock(InstanceBootGroupMemberVO.class);
        when(member.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(member);
        when(instanceBootGroupDao.acquireInLockTable(BOOT_GROUP_ID, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS))
                .thenReturn(null);

        org.junit.Assert.assertThrows(com.cloud.utils.exception.CloudRuntimeException.class,
                () -> guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID));

        org.mockito.Mockito.verify(instanceBootGroupMemberDao, org.mockito.Mockito.never()).expunge(org.mockito.ArgumentMatchers.anyLong());
        org.mockito.Mockito.verify(instanceBootGroupDao, org.mockito.Mockito.never()).releaseFromLockTable(org.mockito.ArgumentMatchers.anyLong());
    }

    /**
     * If the lock acquisition on the originally-targeted boot group fails, but the instance group has
     * since moved to (or been removed from) that group entirely, the busy lock is irrelevant and must
     * not cause a spurious rejection -- it should retarget to wherever the membership actually is now
     * (or no-op if it's gone), not reject a deletion over a boot group that no longer matters.
     */
    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentRetargetsInsteadOfRejectingWhenStaleLockIsBusy() {
        long secondBootGroupId = 2000L;
        InstanceBootGroupMemberVO memberInFirstGroup = mock(InstanceBootGroupMemberVO.class);
        when(memberInFirstGroup.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        InstanceBootGroupMemberVO memberInSecondGroup = mock(InstanceBootGroupMemberVO.class);
        when(memberInSecondGroup.getId()).thenReturn(777L);
        when(memberInSecondGroup.getBootGroupId()).thenReturn(secondBootGroupId);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(memberInFirstGroup, memberInSecondGroup, memberInSecondGroup);
        // The stale target's lock is busy -- but by the time that's discovered, the re-read already
        // shows the membership moved elsewhere, so this must never surface as a thrown rejection.
        when(instanceBootGroupDao.acquireInLockTable(BOOT_GROUP_ID, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS))
                .thenReturn(null);
        when(instanceBootGroupDao.acquireInLockTable(secondBootGroupId, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS))
                .thenReturn(mock(InstanceBootGroupVO.class));

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupMemberDao).expunge(777L);
        org.mockito.Mockito.verify(instanceBootGroupDao, org.mockito.Mockito.never()).releaseFromLockTable(BOOT_GROUP_ID);
        org.mockito.Mockito.verify(instanceBootGroupDao).releaseFromLockTable(secondBootGroupId);
    }

    /**
     * If the instance group is moved to a different boot group while this method waits on the
     * original one's lock, it must retarget and lock the *new* boot group before cascading against
     * it -- cascading under the old (wrong) group's lock would delete the new group's rows while an
     * active orchestration of it could still be reading them.
     */
    @Test
    public void testRemoveInstanceGroupBootGroupMembershipIfPresentRetargetsLockWhenMembershipMoves() {
        long secondBootGroupId = 2000L;
        InstanceBootGroupMemberVO memberInFirstGroup = mock(InstanceBootGroupMemberVO.class);
        when(memberInFirstGroup.getBootGroupId()).thenReturn(BOOT_GROUP_ID);
        InstanceBootGroupMemberVO memberInSecondGroup = mock(InstanceBootGroupMemberVO.class);
        when(memberInSecondGroup.getId()).thenReturn(888L);
        when(memberInSecondGroup.getBootGroupId()).thenReturn(secondBootGroupId);
        when(instanceBootGroupMemberDao.findByMember(InstanceBootGroupMember.MemberType.InstanceGroup, FIRST_GROUP_ID))
                .thenReturn(memberInFirstGroup, memberInSecondGroup, memberInSecondGroup);
        when(instanceBootGroupDao.acquireInLockTable(secondBootGroupId, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS))
                .thenReturn(mock(InstanceBootGroupVO.class));

        guard.removeInstanceGroupBootGroupMembershipIfPresent(FIRST_GROUP_ID);

        org.mockito.Mockito.verify(instanceBootGroupDao).acquireInLockTable(BOOT_GROUP_ID, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS);
        org.mockito.Mockito.verify(instanceBootGroupDao).acquireInLockTable(secondBootGroupId, InstanceBootGroupManagerImpl.BOOT_GROUP_LOCK_WAIT_SECONDS);
        // The first (wrong) boot group's lock is released as soon as the move is noticed, never
        // held across the retarget -- only the second (correct) group's lock covers the cascade.
        org.mockito.Mockito.verify(instanceBootGroupDao).releaseFromLockTable(BOOT_GROUP_ID);
        org.mockito.Mockito.verify(instanceBootGroupDao).releaseFromLockTable(secondBootGroupId);
        org.mockito.Mockito.verify(instanceBootGroupMemberDao).expunge(888L);
    }
}
