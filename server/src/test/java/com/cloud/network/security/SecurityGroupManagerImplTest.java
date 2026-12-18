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
package com.cloud.network.security;

import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.security.SecurityGroupManagerImpl.CidrComparator;
import com.cloud.network.security.dao.SecurityGroupDao;
import com.cloud.network.security.dao.SecurityGroupRuleDao;
import com.cloud.network.security.dao.SecurityGroupVMMapDao;
import com.cloud.uservm.UserVm;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine.State;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.Silent.class)
public class SecurityGroupManagerImplTest {
    private Set<String> cidrs;

    @Mock
    SecurityGroupRuleDao _securityGroupRuleDao;
    @Mock
    SecurityGroupVMMapDao _securityGroupVMMapDao;
    @Mock
    VMInstanceDao _vmDao;
    @Mock
    SecurityGroupDao _securityGroupDao;

    @Spy
    @InjectMocks
    SecurityGroupManagerImpl manager = new SecurityGroupManagerImpl();

    @Test
    public void runningMembershipReplacementRefreshesPeersOfBothGroups() {
        UserVm vm = mockMembershipVm(State.Running);
        when(_securityGroupVMMapDao.expunge(5L)).thenReturn(true);
        when(_securityGroupDao.lockRow(20L, true)).thenReturn(Mockito.mock(SecurityGroupVO.class));
        stubReferencingGroup(10L, 30L, 2L);
        stubReferencingGroup(20L, 40L, 3L);

        Assert.assertEquals(Set.of(1L, 2L, 3L),
                new HashSet<>(manager.replaceInstanceGroupsInTransaction(vm, List.of(20L, 20L))));
        Mockito.verify(_securityGroupVMMapDao).expunge(5L);
        Mockito.verify(_securityGroupVMMapDao).persist(Mockito.argThat(
                mapping -> mapping.getSecurityGroupId() == 20L && mapping.getInstanceId() == 1L));
    }

    @Test
    public void stoppedMembershipCanBeClearedWithoutSchedulingRules() {
        UserVm vm = mockMembershipVm(State.Stopped);
        when(_securityGroupVMMapDao.expunge(5L)).thenReturn(true);

        Assert.assertTrue(manager.replaceInstanceGroupsInTransaction(vm, List.of()).isEmpty());
        Mockito.verify(_securityGroupVMMapDao).expunge(5L);
        Mockito.verifyNoInteractions(_securityGroupRuleDao);
    }

    @Test
    public void missingTargetGroupLeavesMembershipUntouched() {
        UserVm vm = mockMembershipVm(State.Running);

        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.replaceInstanceGroupsInTransaction(vm, List.of(20L)));
        Mockito.verify(_securityGroupVMMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(_securityGroupVMMapDao, Mockito.never()).persist(Mockito.any());
    }

    @Test
    public void unchangedMembershipRequiresNoWritesOrRulesetRefresh() {
        UserVm vm = mockMembershipVm(State.Running);

        Assert.assertTrue(manager.replaceInstanceGroupsInTransaction(vm, List.of(10L, 10L)).isEmpty());
        Mockito.verify(_securityGroupVMMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(_securityGroupVMMapDao, Mockito.never()).persist(Mockito.any());
        Mockito.verifyNoInteractions(_securityGroupRuleDao);
    }

    @Test
    public void transitionalVmRejectsMembershipUpdate() {
        UserVm vm = mockMembershipVm(State.Starting);

        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.replaceInstanceGroupsInTransaction(vm, List.of(20L)));
        Mockito.verifyNoInteractions(_securityGroupVMMapDao);
    }

    @Test
    public void unsupportedVmNetworkRejectsMembershipUpdate() {
        UserVm vm = mockMembershipVm(State.Running);
        Mockito.doReturn(false).when(manager).isVmSecurityGroupEnabled(1L);

        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.replaceInstanceGroupsInTransaction(vm, List.of(20L)));
        Mockito.verifyNoInteractions(_securityGroupVMMapDao);
    }

    private UserVm mockMembershipVm(State state) {
        UserVm vm = Mockito.mock(UserVm.class);
        when(vm.getId()).thenReturn(1L);
        VMInstanceVO lockedVm = Mockito.mock(VMInstanceVO.class);
        when(lockedVm.getState()).thenReturn(state);
        when(_vmDao.lockRow(1L, true)).thenReturn(lockedVm);
        Mockito.doReturn(true).when(manager).isVmSecurityGroupEnabled(1L);
        Mockito.doNothing().when(manager).publishMembershipUsageEvent(Mockito.eq(lockedVm), Mockito.anyLong(), Mockito.anyString());
        SecurityGroupVMMapVO mapping = Mockito.mock(SecurityGroupVMMapVO.class);
        when(mapping.getId()).thenReturn(5L);
        when(mapping.getSecurityGroupId()).thenReturn(10L);
        when(_securityGroupVMMapDao.listByInstanceId(1L)).thenReturn(List.of(mapping));
        return vm;
    }

    private void stubReferencingGroup(long referencedGroupId, long ruleGroupId, long peerVmId) {
        SecurityGroupRuleVO rule = Mockito.mock(SecurityGroupRuleVO.class);
        when(rule.getSecurityGroupId()).thenReturn(ruleGroupId);
        when(_securityGroupRuleDao.listByAllowedSecurityGroupId(referencedGroupId)).thenReturn(List.of(rule));
        when(_securityGroupVMMapDao.listVmIdsBySecurityGroup(ruleGroupId)).thenReturn(List.of(peerVmId));
    }

    @Before
    public void setup() {
        cidrs = new TreeSet<>(new CidrComparator());
    }

    @Test(expected = NumberFormatException.class)
    public void emptyCidrCompareTest() {
        cidrs.add("");
        cidrs.add("");
    }

    @Test(expected = NumberFormatException.class)
    public void faultyCidrCompareTest() {
        cidrs.add("111.222.333.444");
        cidrs.add("111.222.333.444");
    }

    @Test
    public void sameCidrCompareTest() {
        cidrs.add("1.2.3.4/5");
        cidrs.add("1.2.3.4/5");
        Assert.assertEquals("only one element expected", 1, cidrs.size());
        CidrComparator cmp = new CidrComparator();
        Assert.assertEquals("should be 0", 0, cmp.compare("1.2.3.4/5", "1.2.3.4/5"));
    }

    @Test
    public void CidrCompareTest() {
        cidrs.add("1.2.3.4/5");
        cidrs.add("1.2.3.4/6");
        Assert.assertEquals("two element expected", 2, cidrs.size());
        CidrComparator cmp = new CidrComparator();
        Assert.assertEquals("should be 1", 1, cmp.compare("1.2.3.4/5", "1.2.3.4/6"));
        Assert.assertEquals("should be -2", -2, cmp.compare("1.2.3.4/5", "1.2.3.4/3"));
    }
}
