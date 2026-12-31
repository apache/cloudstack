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

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.network.NetworkModel;
import com.cloud.network.security.SecurityRule.SecurityRuleType;
import com.cloud.network.security.dao.SecurityGroupRuleDao;
import com.cloud.network.security.dao.SecurityGroupVMMapDao;
import com.cloud.vm.Nic;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine.State;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.Silent.class)
public class SecurityGroupManagerMigratingMemberTest {

    private static final long VM_ID = 1L;
    private static final long RUNNING_MEMBER_ID = 2L;
    private static final long MIGRATING_MEMBER_ID = 3L;
    private static final long GROUP_ID = 10L;

    @Mock
    SecurityGroupRuleDao _securityGroupRuleDao;
    @Mock
    SecurityGroupVMMapDao _securityGroupVMMapDao;
    @Mock
    NetworkModel _networkModel;
    @Mock
    VMInstanceDao _vmDao;
    @Mock
    VMInstanceVO migratingVm;

    @InjectMocks
    SecurityGroupManagerImpl manager = new SecurityGroupManagerImpl();
    @InjectMocks
    SecurityGroupManagerImpl2 manager2 = new SecurityGroupManagerImpl2();

    @Before
    public void setUp() {
        // The group has a rule that allows its own members
        SecurityGroupVMMapVO groupOfVm = Mockito.mock(SecurityGroupVMMapVO.class);
        when(groupOfVm.getSecurityGroupId()).thenReturn(GROUP_ID);
        when(_securityGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(Collections.singletonList(groupOfVm));

        SecurityGroupRuleVO rule = Mockito.mock(SecurityGroupRuleVO.class);
        when(rule.getProtocol()).thenReturn("tcp");
        when(rule.getStartPort()).thenReturn(80);
        when(rule.getEndPort()).thenReturn(80);
        when(rule.getAllowedNetworkId()).thenReturn(GROUP_ID);
        when(_securityGroupRuleDao.listBySecurityGroupId(GROUP_ID, SecurityRuleType.IngressRule)).thenReturn(Collections.singletonList(rule));

        SecurityGroupVMMapVO runningMember = mockMember(RUNNING_MEMBER_ID, State.Running, "10.1.1.2");
        SecurityGroupVMMapVO migratingMember = mockMember(MIGRATING_MEMBER_ID, State.Migrating, "10.1.1.3");
        // Returns only the members in the requested states, like the query does
        when(_securityGroupVMMapDao.listBySecurityGroup(GROUP_ID, State.Running)).thenReturn(Collections.singletonList(runningMember));
        when(_securityGroupVMMapDao.listBySecurityGroup(GROUP_ID, State.Running, State.Migrating)).thenReturn(Arrays.asList(runningMember, migratingMember));
        when(_vmDao.findById(MIGRATING_MEMBER_ID)).thenReturn(migratingVm);
    }

    private SecurityGroupVMMapVO mockMember(long vmId, State state, String ipAddress) {
        SecurityGroupVMMapVO member = Mockito.mock(SecurityGroupVMMapVO.class);
        when(member.getInstanceId()).thenReturn(vmId);
        when(member.getVmState()).thenReturn(state);
        when(member.getGuestIpAddress()).thenReturn(ipAddress);

        Nic nic = Mockito.mock(Nic.class);
        when(nic.getIPv4Address()).thenReturn(ipAddress);
        when(_networkModel.getDefaultNic(vmId)).thenReturn(nic);
        return member;
    }

    private void assertAllowedCidrs(SecurityGroupManagerImpl securityGroupManager, String... expectedCidrs) {
        Set<String> cidrs = securityGroupManager.generateRulesForVM(VM_ID, SecurityRuleType.IngressRule).values().iterator().next();
        Assert.assertEquals(Set.of(expectedCidrs), Set.copyOf(cidrs));
    }

    @Test
    public void rulesContainMemberThatIsBeingLiveMigrated() {
        when(migratingVm.getHostId()).thenReturn(5L);

        assertAllowedCidrs(manager, "10.1.1.2/32", "10.1.1.3/32");
        assertAllowedCidrs(manager2, "10.1.1.2/32", "10.1.1.3/32");
    }

    @Test
    public void rulesDoNotContainStoppedMemberWhoseVolumesAreBeingMoved() {
        when(migratingVm.getHostId()).thenReturn(null);

        assertAllowedCidrs(manager, "10.1.1.2/32");
        assertAllowedCidrs(manager2, "10.1.1.2/32");
    }
}
