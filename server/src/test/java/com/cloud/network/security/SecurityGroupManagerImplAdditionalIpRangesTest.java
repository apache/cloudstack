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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.api.command.user.securitygroup.CreateSecurityGroupCmd;
import org.apache.cloudstack.api.command.user.securitygroup.UpdateSecurityGroupCmd;
import org.apache.cloudstack.context.CallContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.AdditionalAnswers;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.SecurityGroupRulesCmd;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.security.dao.SecurityGroupDao;
import com.cloud.network.security.dao.SecurityGroupVMMapDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;

@RunWith(MockitoJUnitRunner.Silent.class)
public class SecurityGroupManagerImplAdditionalIpRangesTest {

    private static final long GROUP_ID = 10L;
    private static final long VM_ID = 1L;
    private static final List<Long> VM_IDS = Arrays.asList(VM_ID, 2L);
    private static final List<String> SECONDARY_IPS = Collections.singletonList("192.0.2.11");

    @Mock
    SecurityGroupDao _securityGroupDao;
    @Mock
    SecurityGroupVMMapDao _securityGroupVMMapDao;
    @Mock
    AccountManager _accountMgr;
    @Mock
    Account account;

    @Spy
    @InjectMocks
    SecurityGroupManagerImpl manager = new SecurityGroupManagerImpl();

    @Before
    public void setUp() {
        CallContext.register(mock(User.class), account);
        when(_accountMgr.finalizeOwner(any(), any(), any(), any())).thenReturn(account);
        when(_securityGroupDao.persist(any())).then(AdditionalAnswers.returnsFirstArg());
        when(_securityGroupVMMapDao.listVmIdsBySecurityGroup(GROUP_ID)).thenReturn(VM_IDS);
        doNothing().when(manager).scheduleRulesetUpdateToHosts(anyList(), anyBoolean(), any());
    }

    @After
    public void tearDown() {
        CallContext.unregister();
    }

    private SecurityGroupVO mockExistingGroup(String name, String additionalIpRanges) {
        SecurityGroupVO group = new SecurityGroupVO(name, null, 1L, 2L);
        group.setAdditionalIpRanges(additionalIpRanges);
        when(_securityGroupDao.findById(GROUP_ID)).thenReturn(group);
        when(_securityGroupDao.lockRow(GROUP_ID, true)).thenReturn(group);
        return group;
    }

    private UpdateSecurityGroupCmd mockUpdateCmd(String name, List<String> additionalIpRanges) {
        return mockUpdateCmd(name, additionalIpRanges, null);
    }

    private UpdateSecurityGroupCmd mockUpdateCmd(String name, List<String> additionalIpRanges, Boolean additionalIpRangesArp) {
        UpdateSecurityGroupCmd cmd = mock(UpdateSecurityGroupCmd.class);
        when(cmd.getId()).thenReturn(GROUP_ID);
        when(cmd.getName()).thenReturn(name);
        when(cmd.getAdditionalIpRanges()).thenReturn(additionalIpRanges);
        when(cmd.getAdditionalIpRangesArp()).thenReturn(additionalIpRangesArp);
        return cmd;
    }

    private CreateSecurityGroupCmd mockCreateCmd(List<String> additionalIpRanges, Boolean additionalIpRangesArp) {
        CreateSecurityGroupCmd cmd = mock(CreateSecurityGroupCmd.class);
        when(cmd.getSecurityGroupName()).thenReturn("web");
        when(cmd.getAdditionalIpRanges()).thenReturn(additionalIpRanges);
        when(cmd.getAdditionalIpRangesArp()).thenReturn(additionalIpRangesArp);
        return cmd;
    }

    private SecurityGroupVO createGroup(String additionalIpRanges, boolean additionalIpRangesArp) {
        SecurityGroupVO group = new SecurityGroupVO("web", null, 1L, 2L);
        group.setAdditionalIpRanges(additionalIpRanges);
        group.setAdditionalIpRangesArp(additionalIpRangesArp);
        return group;
    }

    private SecurityGroupRulesCmd generateRulesetCmdForGroups(SecurityGroupVO... groups) {
        List<SecurityGroupVMMapVO> groupsOfVm = new ArrayList<>();
        for (long groupId = 0; groupId < groups.length; groupId++) {
            when(_securityGroupDao.findById(groupId)).thenReturn(groups[(int)groupId]);
            groupsOfVm.add(new SecurityGroupVMMapVO(groupId, VM_ID));
        }
        when(_securityGroupVMMapDao.listByInstanceId(VM_ID)).thenReturn(groupsOfVm);
        doReturn(null).when(manager).getVmTO(VM_ID);

        return manager.generateRulesetCmd("i-2-1-VM", "192.0.2.10", null, "02:00:00:00:00:01", VM_ID, null, 1L, Collections.emptyMap(), Collections.emptyMap(), SECONDARY_IPS);
    }

    @Test
    public void hostBitsAndDuplicatesAreRemoved() {
        List<String> ipRanges = Arrays.asList("203.0.113.77/24", " 192.0.2.5/32", "2001:DB8:0:1::5/64", "203.0.113.0/24", "2001:db8:0:1::/64");

        Assert.assertEquals("203.0.113.0/24,192.0.2.5/32,2001:db8:0:1::/64", manager.normalizeAdditionalIpRanges(ipRanges));
    }

    @Test
    public void noIpRangesAreStoredAsNull() {
        Assert.assertNull(manager.normalizeAdditionalIpRanges(null));
        Assert.assertNull(manager.normalizeAdditionalIpRanges(Collections.emptyList()));
    }

    @Test
    public void ipRangesThatCoverAllAddressesAreRejected() {
        for (String ipRange : Arrays.asList("0.0.0.0/0", "192.0.2.0/0", "192.0.2.0/00", "::/0", "2001:db8::/0")) {
            Assert.assertThrows(ipRange, InvalidParameterValueException.class, () -> manager.normalizeAdditionalIpRanges(Collections.singletonList(ipRange)));
        }
    }

    @Test
    public void invalidIpRangesAreRejected() {
        for (String ipRange : Arrays.asList("", " ", "/", "192.0.2.1", "192.0.2.0/33", "192.0.2.0/-1", "192.0.2.0/24;x", "2001:db8::1", "2001:db8::/129", "2001:db8::/64/64", "default/24")) {
            Assert.assertThrows(ipRange, InvalidParameterValueException.class, () -> manager.normalizeAdditionalIpRanges(Arrays.asList("192.0.2.0/24", ipRange)));
        }
    }

    @Test
    public void listThatDoesNotFitIntoTheColumnIsRejected() {
        List<String> ipRanges = new ArrayList<>();
        while (String.join(",", ipRanges).length() <= 4096) {
            ipRanges.add(String.format("10.%d.%d.0/24", ipRanges.size() / 256, ipRanges.size() % 256));
        }

        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.normalizeAdditionalIpRanges(ipRanges));

        ipRanges.remove(ipRanges.size() - 1);
        Assert.assertEquals(String.join(",", ipRanges), manager.normalizeAdditionalIpRanges(ipRanges));
    }

    @Test
    public void createStoresTheIpRanges() {
        SecurityGroupVO group = manager.createSecurityGroup(mockCreateCmd(Arrays.asList("192.0.2.7/24", "2001:db8::/64"), null));

        Assert.assertEquals("192.0.2.0/24,2001:db8::/64", group.getAdditionalIpRanges());
    }

    @Test
    public void createAllowsArpOnlyOnRequest() {
        List<String> ipRanges = Collections.singletonList("192.0.2.0/24");

        Assert.assertFalse(manager.createSecurityGroup(mockCreateCmd(ipRanges, null)).isAdditionalIpRangesArp());
        Assert.assertTrue(manager.createSecurityGroup(mockCreateCmd(ipRanges, true)).isAdditionalIpRangesArp());
    }

    @Test
    public void createWithInvalidIpRangeDoesNotCreateTheGroup() {
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.createSecurityGroup(mockCreateCmd(Collections.singletonList("0.0.0.0/0"), null)));

        verify(_securityGroupDao, never()).persist(any());
    }

    @Test
    public void updateWithoutIpRangesKeepsTheList() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");

        manager.updateSecurityGroup(mockUpdateCmd("renamed", null));

        Assert.assertEquals("renamed", group.getName());
        Assert.assertEquals("192.0.2.0/24", group.getAdditionalIpRanges());
        verify(manager, never()).scheduleRulesetUpdateToHosts(anyList(), anyBoolean(), any());
    }

    @Test
    public void updateWithTheSameNameAndWithoutIpRangesWritesNothing() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");

        Assert.assertSame(group, manager.updateSecurityGroup(mockUpdateCmd("web", null)));

        verify(_securityGroupDao, never()).update(GROUP_ID, group);
        verify(manager, never()).scheduleRulesetUpdateToHosts(anyList(), anyBoolean(), any());
    }

    @Test
    public void updateReplacesTheListBeforeTheHostsAreUpdated() {
        // the default group cannot be renamed, but its IP ranges can be changed, also when its name is passed along
        SecurityGroupVO group = mockExistingGroup(SecurityGroupManager.DEFAULT_GROUP_NAME, "192.0.2.0/24");

        manager.updateSecurityGroup(mockUpdateCmd(SecurityGroupManager.DEFAULT_GROUP_NAME, Collections.singletonList("198.51.100.0/24")));

        Assert.assertEquals("198.51.100.0/24", group.getAdditionalIpRanges());
        InOrder inOrder = inOrder(_accountMgr, _securityGroupDao, manager);
        inOrder.verify(_accountMgr).checkAccess(account, null, true, group);
        inOrder.verify(_securityGroupDao).update(GROUP_ID, group);
        inOrder.verify(manager).scheduleRulesetUpdateToHosts(VM_IDS, true, null);
    }

    @Test
    public void updateWithEmptyListClearsTheList() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");

        manager.updateSecurityGroup(mockUpdateCmd(null, Collections.emptyList()));

        Assert.assertEquals("web", group.getName());
        Assert.assertNull(group.getAdditionalIpRanges());
        verify(_securityGroupDao).update(GROUP_ID, group);
        verify(manager).scheduleRulesetUpdateToHosts(VM_IDS, true, null);
    }

    @Test
    public void updateWithInvalidIpRangeChangesNothing() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");

        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateSecurityGroup(mockUpdateCmd("renamed", Collections.singletonList("::/0"))));

        Assert.assertEquals("web", group.getName());
        Assert.assertEquals("192.0.2.0/24", group.getAdditionalIpRanges());
        verify(manager, never()).scheduleRulesetUpdateToHosts(anyList(), anyBoolean(), any());
    }

    @Test
    public void arpCanBeSwitchedWithoutPassingTheListAgain() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");

        manager.updateSecurityGroup(mockUpdateCmd(null, null, true));
        Assert.assertTrue(group.isAdditionalIpRangesArp());

        manager.updateSecurityGroup(mockUpdateCmd("web", null, false));
        Assert.assertFalse(group.isAdditionalIpRangesArp());

        Assert.assertEquals("192.0.2.0/24", group.getAdditionalIpRanges());
        verify(_securityGroupDao, times(2)).update(GROUP_ID, group);
        verify(manager, times(2)).scheduleRulesetUpdateToHosts(VM_IDS, true, null);
    }

    @Test
    public void newListKeepsTheArpSetting() {
        SecurityGroupVO group = mockExistingGroup("web", "192.0.2.0/24");
        group.setAdditionalIpRangesArp(true);

        manager.updateSecurityGroup(mockUpdateCmd(null, Collections.singletonList("198.51.100.0/24")));

        Assert.assertTrue(group.isAdditionalIpRangesArp());
    }

    @Test
    public void rulesetContainsTheIpRangesOfAllGroupsOfTheInstance() {
        SecurityGroupRulesCmd cmd = generateRulesetCmdForGroups(createGroup("203.0.113.0/24,2001:db8::/64", false), createGroup(null, false),
                createGroup("198.51.100.0/24,203.0.113.0/24", false));

        Assert.assertEquals(Arrays.asList("198.51.100.0/24", "2001:db8::/64", "203.0.113.0/24"), cmd.getAdditionalIpRanges());
        Assert.assertEquals(Collections.emptyList(), cmd.getAdditionalIpRangesWithArp());
        // the Instance may use ARP for its secondary IPs, so the IP ranges must not end up there
        Assert.assertEquals(SECONDARY_IPS, cmd.getSecIps());
    }

    @Test
    public void rulesetAllowsArpOnlyForTheIpv4RangesOfGroupsThatPermitIt() {
        SecurityGroupRulesCmd cmd = generateRulesetCmdForGroups(createGroup("203.0.113.0/24,2001:db8::/64", true), createGroup("198.51.100.0/24,203.0.113.0/24", false),
                createGroup("192.0.2.128/25", true));

        Assert.assertEquals(Arrays.asList("192.0.2.128/25", "198.51.100.0/24", "2001:db8::/64", "203.0.113.0/24"), cmd.getAdditionalIpRanges());
        Assert.assertEquals(Arrays.asList("192.0.2.128/25", "203.0.113.0/24"), cmd.getAdditionalIpRangesWithArp());
    }

    @Test
    public void rulesetHasNoIpRangesIfNoGroupHasAny() {
        SecurityGroupRulesCmd cmd = generateRulesetCmdForGroups(createGroup(null, false), createGroup(null, true));

        Assert.assertEquals(Collections.emptyList(), cmd.getAdditionalIpRanges());
        Assert.assertEquals(Collections.emptyList(), cmd.getAdditionalIpRangesWithArp());
    }
}
