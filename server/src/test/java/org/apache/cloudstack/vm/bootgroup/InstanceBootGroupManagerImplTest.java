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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceBootGroupReadinessRule;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceBootGroupReadinessRuleService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.ResourceUnavailableException;
import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.InstanceGroupVMMapVO;
import com.cloud.vm.InstanceGroupVO;
import com.cloud.vm.UserVmService;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.dao.InstanceBootGroupDao;
import com.cloud.vm.dao.InstanceBootGroupDetailsDao;
import com.cloud.vm.dao.InstanceBootGroupMemberDao;
import com.cloud.vm.dao.InstanceGroupDao;
import com.cloud.vm.dao.InstanceGroupVMMapDao;
import com.cloud.vm.dao.UserVmDao;

@RunWith(MockitoJUnitRunner.class)
public class InstanceBootGroupManagerImplTest {

    private static final long ACCOUNT_ID = 1L;
    private static final long DOMAIN_ID = 1L;
    private static final long GROUP_ID = 500L;
    private static final long MEMBER_ID_1 = 601L;
    private static final long MEMBER_ID_2 = 602L;
    private static final long VM_ID_1 = 701L;
    private static final long VM_ID_2 = 702L;
    private static final long INSTANCE_GROUP_ID = 801L;

    @InjectMocks
    InstanceBootGroupManagerImpl manager;

    @Mock
    InstanceBootGroupDao instanceBootGroupDao;
    @Mock
    InstanceBootGroupMemberDao instanceBootGroupMemberDao;
    @Mock
    UserVmService userVmService;
    @Mock
    UserVmDao userVmDao;
    @Mock
    InstanceGroupDao instanceGroupDao;
    @Mock
    InstanceGroupVMMapDao instanceGroupVMMapDao;
    @Mock
    VirtualMachineManager virtualMachineManager;
    @Mock
    InstanceBootGroupReadinessRuleService instanceBootGroupReadinessRuleService;
    @Mock
    InstanceBootGroupDetailsDao instanceBootGroupDetailsDao;

    private static final long CALLER_USER_ID = 2L;
    private static final long CALLER_ACCOUNT_ID = 3L;

    private static final Class<?> VM_PROGRESS_CLASS;

    static {
        try {
            VM_PROGRESS_CLASS = Class.forName(InstanceBootGroupManagerImpl.class.getName() + "$VmProgress");
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // CallContext orchestration (runTierConcurrently / waitForTierReady) runs its per-VM actions on
    // real pooled threads, so a MockedStatic<CallContext> (thread-confined) can't be used here — the
    // worker threads would fall through to the real static methods and NPE on the uninitialized
    // entity manager. Instead we back CallContext with a minimal real registration, resolvable from
    // any thread via its normal ThreadLocal-based mechanism.
    @Before
    public void setUp() {
        EntityManager entityManager = mock(EntityManager.class);
        Account callerAccount = mock(Account.class);
        when(callerAccount.getId()).thenReturn(CALLER_ACCOUNT_ID);
        User callerUser = mock(User.class);
        when(callerUser.getId()).thenReturn(CALLER_USER_ID);
        when(entityManager.findById(eq(Account.class), any(Long.class))).thenReturn(callerAccount);
        when(entityManager.findById(eq(User.class), any(Long.class))).thenReturn(callerUser);
        CallContext.init(entityManager);
        CallContext.register(callerUser, callerAccount);
        // Default to lock always acquired -- tests exercising the "busy" rejection override this.
        Mockito.lenient().when(instanceBootGroupDao.acquireInLockTable(anyLong(), anyInt())).thenReturn(mock(InstanceBootGroupVO.class));
    }

    @After
    public void tearDown() {
        CallContext.unregisterAll();
    }

    //
    // Helpers
    //

    private InstanceBootGroupVO newGroup(long id, String name) {
        InstanceBootGroupVO group = Mockito.spy(new InstanceBootGroupVO(name, "desc", ACCOUNT_ID, DOMAIN_ID));
        Mockito.lenient().doReturn(id).when(group).getId();
        return group;
    }

    private InstanceBootGroupMemberVO newMember(long id, long bootGroupId, InstanceBootGroupMember.MemberType type, long memberId, int order) {
        InstanceBootGroupMemberVO member = Mockito.spy(new InstanceBootGroupMemberVO(bootGroupId, type, memberId, order));
        Mockito.lenient().doReturn(id).when(member).getId();
        return member;
    }

    private Object invokePrivate(String name, Class<?>[] paramTypes, Object... args) throws Exception {
        Method m = InstanceBootGroupManagerImpl.class.getDeclaredMethod(name, paramTypes);
        m.setAccessible(true);
        try {
            return m.invoke(manager, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) {
                throw (Exception) e.getCause();
            }
            throw e;
        }
    }

    private Object newVmProgress(long vmId, Long memberId) throws Exception {
        Constructor<?> ctor = VM_PROGRESS_CLASS.getDeclaredConstructor(long.class, Long.class);
        ctor.setAccessible(true);
        return ctor.newInstance(vmId, memberId);
    }

    private void setProgressField(Object progress, String field, Object value) throws Exception {
        Field f = VM_PROGRESS_CLASS.getDeclaredField(field);
        f.setAccessible(true);
        f.set(progress, value);
    }

    private Object getProgressField(Object progress, String field) throws Exception {
        Field f = VM_PROGRESS_CLASS.getDeclaredField(field);
        f.setAccessible(true);
        return f.get(progress);
    }

    //
    // effective* config-override resolution
    //

    @Test
    public void testEffectiveTimeoutSecondsUsesOverrideWhenPresent() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(GROUP_ID, InstanceBootGroupManagerImpl.ReadinessAttemptTimeoutSeconds.key()))
                .thenReturn("120");
        long result = (Long) invokePrivate("effectiveTimeoutSeconds", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(120L, result);
    }

    @Test
    public void testEffectiveTimeoutSecondsFallsBackToConfigDefault() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(GROUP_ID, InstanceBootGroupManagerImpl.ReadinessAttemptTimeoutSeconds.key()))
                .thenReturn(null);
        long result = (Long) invokePrivate("effectiveTimeoutSeconds", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(300L, result);
    }

    @Test
    public void testEffectiveMaxRetryAttemptsUsesOverrideWhenPresent() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(GROUP_ID, InstanceBootGroupManagerImpl.ReadinessMaxRetryAttempts.key()))
                .thenReturn("2");
        long result = (Long) invokePrivate("effectiveMaxRetryAttempts", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(2L, result);
    }

    @Test
    public void testEffectiveMaxRetryAttemptsFallsBackToConfigDefault() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        long result = (Long) invokePrivate("effectiveMaxRetryAttempts", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(5L, result);
    }

    @Test
    public void testEffectiveInitialDelaySecondsUsesOverrideWhenPresent() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(GROUP_ID, InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key()))
                .thenReturn("5");
        long result = (Long) invokePrivate("effectiveInitialDelaySeconds", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(5L, result);
    }

    @Test
    public void testEffectiveInitialDelaySecondsFallsBackToConfigDefault() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        long result = (Long) invokePrivate("effectiveInitialDelaySeconds", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertEquals(30L, result);
    }

    @Test
    public void testEffectiveRebootOnRetryUsesOverrideWhenPresent() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(GROUP_ID, InstanceBootGroupManagerImpl.ReadinessRebootOnRetry.key()))
                .thenReturn("true");
        boolean result = (Boolean) invokePrivate("effectiveRebootOnRetry", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertTrue(result);
    }

    @Test
    public void testEffectiveRebootOnRetryFallsBackToConfigDefault() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        boolean result = (Boolean) invokePrivate("effectiveRebootOnRetry", new Class<?>[]{InstanceBootGroupVO.class}, group);
        assertFalse(result);
    }

    @Test
    public void testEffectivePollIntervalSecondsIsGlobalOnly() throws Exception {
        long result = (Long) invokePrivate("effectivePollIntervalSeconds", new Class<?>[]{});
        assertEquals(10L, result);
        verifyNoInteractions(instanceBootGroupDetailsDao);
    }

    @Test
    public void testEffectiveReadinessCheckConcurrencyIsGlobalOnly() throws Exception {
        long result = (Long) invokePrivate("effectiveReadinessCheckConcurrency", new Class<?>[]{});
        assertEquals(10L, result);
        verifyNoInteractions(instanceBootGroupDetailsDao);
    }

    //
    // Tier grouping
    //

    @Test
    @SuppressWarnings("unchecked")
    public void testGroupByOrderGroupsAndSortsAscending() throws Exception {
        InstanceBootGroupMemberVO m3 = newMember(1L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 901L, 3);
        InstanceBootGroupMemberVO m1a = newMember(2L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 902L, 1);
        InstanceBootGroupMemberVO m2 = newMember(3L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 903L, 2);
        InstanceBootGroupMemberVO m1b = newMember(4L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 904L, 1);
        List<InstanceBootGroupMemberVO> members = List.of(m3, m1a, m2, m1b);

        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = (Map<Integer, List<InstanceBootGroupMemberVO>>)
                invokePrivate("groupByOrder", new Class<?>[]{List.class}, members);

        assertEquals(List.of(1, 2, 3), new ArrayList<>(tiers.keySet()));
        assertEquals(2, tiers.get(1).size());
        assertEquals(1, tiers.get(2).size());
        assertEquals(1, tiers.get(3).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGroupByOrderDescendingSortsDescending() throws Exception {
        InstanceBootGroupMemberVO m3 = newMember(1L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 901L, 3);
        InstanceBootGroupMemberVO m1 = newMember(2L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 902L, 1);
        InstanceBootGroupMemberVO m2 = newMember(3L, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, 903L, 2);
        List<InstanceBootGroupMemberVO> members = List.of(m3, m1, m2);

        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = (Map<Integer, List<InstanceBootGroupMemberVO>>)
                invokePrivate("groupByOrderDescending", new Class<?>[]{List.class}, members);

        assertEquals(List.of(3, 2, 1), new ArrayList<>(tiers.keySet()));
    }

    //
    // resolveVmIds
    //

    @Test
    @SuppressWarnings("unchecked")
    public void testResolveVmIdsDirectVmMember() throws Exception {
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        List<Long> ids = (List<Long>) invokePrivate("resolveVmIds", new Class<?>[]{List.class}, List.of(member));
        assertEquals(List.of(VM_ID_1), ids);
        verifyNoInteractions(instanceGroupVMMapDao);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testResolveVmIdsInstanceGroupMemberExpandsToGroupVms() throws Exception {
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        InstanceGroupVMMapVO map1 = new InstanceGroupVMMapVO(INSTANCE_GROUP_ID, VM_ID_1);
        InstanceGroupVMMapVO map2 = new InstanceGroupVMMapVO(INSTANCE_GROUP_ID, VM_ID_2);
        when(instanceGroupVMMapDao.listByGroupId(INSTANCE_GROUP_ID)).thenReturn(List.of(map1, map2));

        List<Long> ids = (List<Long>) invokePrivate("resolveVmIds", new Class<?>[]{List.class}, List.of(member));
        assertEquals(List.of(VM_ID_1, VM_ID_2), ids);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testResolveVmIdsMixedMembers() throws Exception {
        InstanceBootGroupMemberVO vmMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_2, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 2);
        InstanceGroupVMMapVO map1 = new InstanceGroupVMMapVO(INSTANCE_GROUP_ID, VM_ID_2);
        when(instanceGroupVMMapDao.listByGroupId(INSTANCE_GROUP_ID)).thenReturn(List.of(map1));

        List<Long> ids = (List<Long>) invokePrivate("resolveVmIds", new Class<?>[]{List.class}, List.of(vmMember, groupMember));
        assertEquals(List.of(VM_ID_1, VM_ID_2), ids);
    }

    //
    // anchorInitialDelay
    //

    @Test
    public void testAnchorInitialDelayNotAlreadyRunningAnchorsToNow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        Object progress = newVmProgress(VM_ID_1, MEMBER_ID_1);
        UserVmVO vm = mock(UserVmVO.class);

        long before = System.currentTimeMillis();
        invokePrivate("anchorInitialDelay", new Class<?>[]{InstanceBootGroupVO.class, VM_PROGRESS_CLASS, UserVmVO.class, boolean.class},
                group, progress, vm, false);
        long after = System.currentTimeMillis();

        long entered = (Long) getProgressField(progress, "enteredWaitAtMs");
        long lastBooted = (Long) getProgressField(progress, "lastBootedAtMs");
        assertTrue(entered >= before && entered <= after);
        assertEquals(entered, lastBooted);
    }

    @Test
    public void testAnchorInitialDelayAlreadyRunningUsesPowerStateUpdateTime() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        Object progress = newVmProgress(VM_ID_1, MEMBER_ID_1);
        UserVmVO vm = mock(UserVmVO.class);
        Date powerStateTime = new Date(System.currentTimeMillis() - 5000);
        when(vm.getPowerStateUpdateTime()).thenReturn(powerStateTime);

        invokePrivate("anchorInitialDelay", new Class<?>[]{InstanceBootGroupVO.class, VM_PROGRESS_CLASS, UserVmVO.class, boolean.class},
                group, progress, vm, true);

        long lastBooted = (Long) getProgressField(progress, "lastBootedAtMs");
        assertEquals(powerStateTime.getTime(), lastBooted);
    }

    @Test
    public void testAnchorInitialDelayAlreadyRunningWithNullPowerStateFallsBackToNow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        Object progress = newVmProgress(VM_ID_1, MEMBER_ID_1);
        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getPowerStateUpdateTime()).thenReturn(null);

        long before = System.currentTimeMillis();
        invokePrivate("anchorInitialDelay", new Class<?>[]{InstanceBootGroupVO.class, VM_PROGRESS_CLASS, UserVmVO.class, boolean.class},
                group, progress, vm, true);
        long after = System.currentTimeMillis();

        long lastBooted = (Long) getProgressField(progress, "lastBootedAtMs");
        assertTrue(lastBooted >= before && lastBooted <= after);
    }

    //
    // halt
    //

    @Test
    public void testHaltDoesNotThrow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        invokePrivate("halt", new Class<?>[]{InstanceBootGroupVO.class, String.class}, group, "some reason");
    }

    //
    // checkVmReadiness
    //

    /**
     * Regression test: with maxAttempts retry attempts configured, a permanently-failing check must
     * be evaluated exactly maxAttempts times and halt on that Nth attempt — not on an (N+1)th call,
     * and the halt message must report "N/N", not "(N+1)/N".
     */
    @Test
    public void testCheckVmReadinessGivesUpAfterExactlyMaxAttemptsNotOneMore() throws Exception {
        final long maxAttempts = 3L;
        final long timeoutSeconds = 60L;
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getName()).thenReturn("vm1");
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        Map<Long, InstanceBootGroupMemberVO> memberById = new HashMap<>();
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();

        CloudRuntimeException thrown = null;
        for (int call = 1; call <= maxAttempts; call++) {
            // Simulate this poll landing after the current attempt's full timeout window has already
            // elapsed, so each call consumes exactly one attempt instead of being treated as a poll
            // still within the same window.
            setProgressField(progress, "enteredWaitAtMs", System.currentTimeMillis() - timeoutSeconds * 1000L);
            setProgressField(progress, "attemptWindowAnchored", true);
            try {
                manager.checkVmReadiness(group, progress, memberById, membersReadyStatus, maxAttempts, timeoutSeconds, false);
            } catch (CloudRuntimeException e) {
                thrown = e;
            }
            if (call < maxAttempts) {
                assertFalse("must not give up before the final allowed attempt", progress.gaveUp);
            }
        }

        assertTrue("must give up on the final allowed attempt", progress.gaveUp);
        assertTrue("the final attempt must halt with an exception", thrown != null);
        assertTrue("halt message must report the capped attempt count (3/3), not 4/3: " + thrown.getMessage(),
                thrown.getMessage().contains("failed readiness after 3/3 retry attempts"));
        verify(instanceBootGroupReadinessRuleService, Mockito.times((int) maxAttempts))
                .evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any());
    }

    //
    // Readiness/retry/quorum edge-case reproductions. Each of these fails against the current,
    // unfixed code and is expected to flip green once the corresponding root cause is fixed.
    //

    /**
     * A readiness check that's still NotReady must not consume a retry attempt until the full
     * attempt-timeout window has actually elapsed — only a few ms have passed here (well inside a
     * 300s window), so this poll must leave retryAttempts untouched and keep waiting.
     */
    @Test
    public void testCheckVmReadinessDoesNotConsumeARetryWithinTheSameAttemptWindow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);
        long now = System.currentTimeMillis();
        setProgressField(progress, "enteredWaitAtMs", now);
        setProgressField(progress, "lastBootedAtMs", now - 60_000L); // well past any initial delay

        UserVmVO vm = mock(UserVmVO.class);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 5L, 300L, false);

        assertEquals("a poll well inside the attempt-timeout window must not consume a retry",
                0, progress.retryAttempts);
        assertFalse(progress.gaveUp);
    }

    /**
     * The same per-poll-not-per-window rule must apply when the readiness check itself reports
     * Error (e.g. "no running VR found") rather than NotReady — today both statuses are handled
     * identically, so fixing the retry-window bug above should fix this case too.
     */
    @Test
    public void testCheckVmReadinessErrorStatusAlsoRespectsTheAttemptWindow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);
        long now = System.currentTimeMillis();
        setProgressField(progress, "enteredWaitAtMs", now);
        setProgressField(progress, "lastBootedAtMs", now - 60_000L);

        UserVmVO vm = mock(UserVmVO.class);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Error);

        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 5L, 300L, false);

        assertEquals("an Error poll well inside the attempt-timeout window must not consume a retry either",
                0, progress.retryAttempts);
        assertFalse(progress.gaveUp);
    }

    /**
     * With reboot-on-retry enabled, a retry must still only fire once per genuinely-exhausted
     * attempt window — not once per poll. Two checkVmReadiness calls back-to-back (no real time
     * elapsed) must not reboot the VM twice, or even once, this soon.
     */
    @Test
    public void testCheckVmReadinessDoesNotRebootOnEveryPollWithinTheSameAttemptWindow() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);
        long now = System.currentTimeMillis();
        setProgressField(progress, "enteredWaitAtMs", now);
        setProgressField(progress, "lastBootedAtMs", now - 60_000L);

        UserVmVO vm = mock(UserVmVO.class);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 5L, 300L, true);
        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 5L, 300L, true);

        verify(virtualMachineManager, never()).reboot(anyString(), any());
    }

    /**
     * When the configured initial delay (here 40s) is at or above the attempt timeout (30s),
     * the very first real check must still get a positive time budget — not an already-exhausted
     * (0ms) one computed from the VM's start time instead of from when this check actually begins.
     */
    @Test
    public void testCheckVmReadinessInitialDelayAtOrAboveTimeoutStillGetsAPositiveBudget() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("40");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);
        long now = System.currentTimeMillis();
        // The 40s initial delay has just elapsed since boot — this is the first real check.
        setProgressField(progress, "enteredWaitAtMs", now - 40_000L);
        setProgressField(progress, "lastBootedAtMs", now - 40_000L);

        UserVmVO vm = mock(UserVmVO.class);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        ArgumentCaptor<Long> remainingMsCaptor = ArgumentCaptor.forClass(Long.class);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), remainingMsCaptor.capture(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        // attemptTimeoutSeconds=30 < initialDelaySeconds=40.
        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 1L, 30L, false);

        assertTrue("the first check after the initial delay must get a positive time budget, not 0ms: " + remainingMsCaptor.getValue(),
                remainingMsCaptor.getValue() > 0);
    }

    /**
     * A failed reboot (e.g. "Domain not found" because the underlying qemu process was
     * killed) must be treated as a failed attempt for that one VM, not escalate into an uncaught
     * exception that aborts the whole group — HA should get a chance to recover the VM instead.
     */
    @Test
    public void testCheckVmReadinessFailedRebootIsTreatedAsAFailedAttemptNotAFatalAbort() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupManagerImpl.VmProgress progress = new InstanceBootGroupManagerImpl.VmProgress(VM_ID_1, MEMBER_ID_1);
        long now = System.currentTimeMillis();
        setProgressField(progress, "lastBootedAtMs", now - 60_000L); // well past any initial delay
        setProgressField(progress, "enteredWaitAtMs", now - 300_000L); // this attempt's window has fully elapsed
        setProgressField(progress, "attemptWindowAnchored", true);

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getUuid()).thenReturn("vm-uuid-1");
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);
        Mockito.doThrow(new CloudRuntimeException("Domain not found"))
                .when(virtualMachineManager).reboot(eq("vm-uuid-1"), any());

        manager.checkVmReadiness(group, progress, new HashMap<>(), new HashMap<>(), 5L, 300L, true);

        assertFalse("a single failed reboot must not give up on the VM entirely", progress.gaveUp);
    }

    /**
     * A VM that fails to even START (insufficient capacity, host briefly disconnected) must
     * not immediately abort the whole tier/group — a transient failure should be retried (bounded)
     * rather than escalated on the very first attempt.
     */
    @Test
    public void testStartInstanceBootGroupRetriesATransientStartFailureInsteadOfAbortingImmediately() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        // First attempt fails as if the host were briefly disconnected; the VM is startable again
        // immediately after (simulating the host reconnecting).
        Mockito.doThrow(new ResourceUnavailableException("host disconnected", VirtualMachine.class, 0L))
                .doNothing()
                .when(userVmService).startVirtualMachine(vm, null);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.startInstanceBootGroup(group); // must not throw — the transient failure should be retried

        verify(userVmService, Mockito.times(2)).startVirtualMachine(vm, null);
    }

    /**
     * {@code VirtualMachineManagerImpl.retrieveVmFromJobOutcome} wraps a work-job's
     * ResourceUnavailableException in a generic unchecked RuntimeException -- the retry must still
     * recognize it as transient (via its cause chain) instead of escalating on the first attempt.
     */
    @Test
    public void testStartInstanceBootGroupRetriesAWrappedResourceUnavailableException() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        RuntimeException wrapped = new RuntimeException("Unable to retrieve result from job",
                new java.util.concurrent.ExecutionException(new ResourceUnavailableException("host disconnected", VirtualMachine.class, 0L)));
        Mockito.doThrow(wrapped)
                .doNothing()
                .when(userVmService).startVirtualMachine(vm, null);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.startInstanceBootGroup(group); // must not throw — the wrapped cause must still be recognized as transient

        verify(userVmService, Mockito.times(2)).startVirtualMachine(vm, null);
    }

    /**
     * A second start while one is already in progress on the same boot group must be refused
     * outright, not queued behind the first -- the lock-busy path must surface as a clear error.
     */
    @Test(expected = CloudRuntimeException.class)
    public void testStartInstanceBootGroupRefusesWhenGroupIsAlreadyLocked() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        when(instanceBootGroupDao.acquireInLockTable(eq(GROUP_ID), anyInt())).thenReturn(null);

        manager.startInstanceBootGroup(group);
    }

    /**
     * A VM that can never start at all must not prevent the MemberQuorum rule from getting a
     * chance to decide the tier is good enough anyway (here, 1 of 2 members is sufficient).
     */
    @Test
    public void testStartInstanceBootGroupLetsQuorumDecideWhenOneVmInATierCannotStart() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(groupMember));
        InstanceGroupVMMapVO map1 = new InstanceGroupVMMapVO(INSTANCE_GROUP_ID, VM_ID_1);
        InstanceGroupVMMapVO map2 = new InstanceGroupVMMapVO(INSTANCE_GROUP_ID, VM_ID_2);
        when(instanceGroupVMMapDao.listByGroupId(INSTANCE_GROUP_ID)).thenReturn(List.of(map1, map2));

        UserVmVO vm1 = mock(UserVmVO.class);
        when(vm1.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm1);
        UserVmVO vm2 = mock(UserVmVO.class);
        when(vm2.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_2)).thenReturn(vm2);

        // VM_ID_1 can never be started (e.g. insufficient capacity); VM_ID_2 starts fine.
        Mockito.doThrow(new CloudRuntimeException("insufficient capacity")).when(userVmService).startVirtualMachine(vm1, null);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_2), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);
        // A quorum rule needing only 1 of 2 members should be consulted and satisfied even though
        // VM_ID_1 could never be started.
        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(eq(GROUP_ID), eq(INSTANCE_GROUP_ID), any(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.startInstanceBootGroup(group); // must not throw — the quorum rule should get a chance to decide

        verify(instanceBootGroupReadinessRuleService).evaluateInstanceGroupReadiness(eq(GROUP_ID), eq(INSTANCE_GROUP_ID), any(), any());
    }

    /**
     * A stop that could not actually stop a VM (e.g. host unreachable) must not silently
     * report success — the caller needs some way to know it didn't fully succeed. This test accepts
     * either sanctioned fix shape (throw, or return/expose a partial-failure list); as written it
     * checks for a thrown exception — update it if the team instead chooses to expose a failure list.
     */
    @Test
    public void testStopInstanceBootGroupSurfacesFailuresInsteadOfSilentlySucceeding() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        Mockito.doThrow(new CloudRuntimeException("host unreachable")).when(userVmService).stopVirtualMachine(VM_ID_1, false);

        List<String> failures = manager.stopInstanceBootGroup(group, false);

        assertFalse("a stop failure must be surfaced to the caller instead of silently discarded", failures.isEmpty());
    }

    /**
     * {@code UserVmService.stopVirtualMachine} can return {@code null} instead of throwing when it
     * didn't actually stop the VM (e.g. host unreachable) -- that must be surfaced as a failure too,
     * not just a thrown exception.
     */
    @Test
    public void testStopInstanceBootGroupTreatsANullStopResultAsAFailure() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(userVmService.stopVirtualMachine(VM_ID_1, false)).thenReturn(null);

        List<String> failures = manager.stopInstanceBootGroup(group, false);

        assertFalse("a null stop result must be surfaced as a failure instead of silently discarded", failures.isEmpty());
    }

    //
    // checkInstanceGroupMembersReady
    //

    private static final Class<?>[] CHECK_GROUP_MEMBERS_READY_PARAMS =
            new Class<?>[]{InstanceBootGroupVO.class, List.class, Map.class, Map.class};

    @Test
    public void testCheckInstanceGroupMembersReadyEmptyTierMembersIsVacuouslySettled() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        Map<Long, Object> progressByVmId = new HashMap<>();
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, Collections.emptyList(), progressByVmId, membersReadyStatus);

        verifyNoInteractions(instanceGroupDao);
        verifyNoInteractions(instanceBootGroupReadinessRuleService);
        assertTrue(membersReadyStatus.isEmpty());
    }

    @Test
    public void testCheckInstanceGroupMembersReadySkipsAlreadyReadyMember() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        Map<Long, Object> progressByVmId = new HashMap<>();
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, true);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);

        verifyNoInteractions(instanceGroupDao);
        verifyNoInteractions(instanceBootGroupReadinessRuleService);
    }

    @Test
    public void testCheckInstanceGroupMembersReadySkipsWhenMembersNotSettledYet() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        Object progress = newVmProgress(VM_ID_1, MEMBER_ID_1); // ready=false, gaveUp=false

        Map<Long, Object> progressByVmId = new HashMap<>();
        progressByVmId.put(VM_ID_1, progress);
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(mock(InstanceGroupVO.class));

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);

        verifyNoInteractions(instanceBootGroupReadinessRuleService);
        assertFalse(membersReadyStatus.get(MEMBER_ID_1));
    }

    @Test
    public void testCheckInstanceGroupMembersReadyEvaluatesImmediatelyWhenNoMatchingVmProgress() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(mock(InstanceGroupVO.class));
        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(GROUP_ID, INSTANCE_GROUP_ID, Collections.emptySet(), Collections.emptySet()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        Map<Long, Object> progressByVmId = new HashMap<>(); // empty: no progress references this member
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);

        assertTrue(membersReadyStatus.get(MEMBER_ID_1));
        verify(instanceBootGroupReadinessRuleService).evaluateInstanceGroupReadiness(GROUP_ID, INSTANCE_GROUP_ID, Collections.emptySet(), Collections.emptySet());
    }

    @Test
    public void testCheckInstanceGroupMembersReadyPassesGaveUpVmIdsAsPermanentlyFailedAndMarksReady() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(mock(InstanceGroupVO.class));

        Object progress1 = newVmProgress(VM_ID_1, MEMBER_ID_1);
        setProgressField(progress1, "gaveUp", true);
        Object progress2 = newVmProgress(VM_ID_2, MEMBER_ID_1);
        setProgressField(progress2, "ready", true);

        Map<Long, Object> progressByVmId = new HashMap<>();
        progressByVmId.put(VM_ID_1, progress1);
        progressByVmId.put(VM_ID_2, progress2);
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);

        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(GROUP_ID, INSTANCE_GROUP_ID, Set.of(VM_ID_1), Set.of(VM_ID_1, VM_ID_2)))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);

        assertTrue(membersReadyStatus.get(MEMBER_ID_1));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testCheckInstanceGroupMembersReadyHaltsAndThrowsOnErrorStatus() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        InstanceGroupVO ig = mock(InstanceGroupVO.class);
        when(ig.getName()).thenReturn("grp");
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(ig);
        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(eq(GROUP_ID), eq(INSTANCE_GROUP_ID), any(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Error);

        Map<Long, Object> progressByVmId = new HashMap<>();
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);
    }

    /**
     * Unlike the NotReady branch just below (which only halts once every member is settled), the
     * Error branch above currently halts unconditionally — even when another member of the same
     * Instance Group is still mid-retry (neither ready nor gaveUp). A transient Error on one member
     * must not abort the tier while a sibling still has retries left.
     */
    @Test
    public void testCheckInstanceGroupMembersReadyDoesNotHaltOnErrorWhileAnotherMemberStillHasRetriesLeft() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(mock(InstanceGroupVO.class));

        Object readyProgress = newVmProgress(VM_ID_1, MEMBER_ID_1);
        setProgressField(readyProgress, "ready", true);
        Object stillTryingProgress = newVmProgress(VM_ID_2, MEMBER_ID_1); // ready=false, gaveUp=false — still has retries left

        Map<Long, Object> progressByVmId = new HashMap<>();
        progressByVmId.put(VM_ID_1, readyProgress);
        progressByVmId.put(VM_ID_2, stillTryingProgress);
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);

        // The group's own rule reports a transient Error on this particular poll (e.g. one member's
        // port check hasn't come up yet).
        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(eq(GROUP_ID), eq(INSTANCE_GROUP_ID), any(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Error);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);

        assertFalse("must not mark the member ready while genuinely Error/unsettled", membersReadyStatus.get(MEMBER_ID_1));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testCheckInstanceGroupMembersReadyHaltsAndThrowsWhenNotReadyAndAllMembersSettled() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO groupMember = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.InstanceGroup, INSTANCE_GROUP_ID, 1);
        InstanceGroupVO ig = mock(InstanceGroupVO.class);
        when(ig.getName()).thenReturn("grp");
        when(instanceGroupDao.findById(INSTANCE_GROUP_ID)).thenReturn(ig);

        Object progress1 = newVmProgress(VM_ID_1, MEMBER_ID_1);
        setProgressField(progress1, "ready", true);
        Map<Long, Object> progressByVmId = new HashMap<>();
        progressByVmId.put(VM_ID_1, progress1);
        Map<Long, Boolean> membersReadyStatus = new HashMap<>();
        membersReadyStatus.put(MEMBER_ID_1, false);

        when(instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(eq(GROUP_ID), eq(INSTANCE_GROUP_ID), any(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        invokePrivate("checkInstanceGroupMembersReady", CHECK_GROUP_MEMBERS_READY_PARAMS,
                group, List.of(groupMember), progressByVmId, membersReadyStatus);
    }

    //
    // startInstanceBootGroup / stopInstanceBootGroup / rebootInstanceBootGroup — small fast end-to-end flows
    //

    @Test
    public void testStartInstanceBootGroupSingleTierSingleVmReadyImmediately() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.startInstanceBootGroup(group);

        verify(userVmService).startVirtualMachine(vm, null);
        verify(instanceBootGroupReadinessRuleService, Mockito.atLeastOnce())
                .evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any());
    }

    @Test
    public void testStartInstanceBootGroupAlreadyRunningVmSkipsStartCall() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        when(vm.getPowerStateUpdateTime()).thenReturn(new Date(System.currentTimeMillis() - 1000));
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.startInstanceBootGroup(group);

        verify(userVmService, never()).startVirtualMachine(any(), any());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testStartInstanceBootGroupHaltsOnExhaustedRetriesAndSkipsLaterTiers() throws Throwable {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member1 = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        InstanceBootGroupMemberVO member2 = newMember(MEMBER_ID_2, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_2, 2);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member1, member2));

        UserVmVO vm1 = mock(UserVmVO.class);
        when(vm1.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm1);

        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessMaxRetryAttempts.key())))
                .thenReturn("0");
        // A small but positive timeout keeps the tier's overall max-wait bound real (zero would make
        // the wait loop never run at all, since it too derives from the timeout). The tier's overall
        // max-wait and a single VM's per-attempt window are numerically equal with maxAttempts=0, so
        // the overall bound — not the per-VM halt branch — is what actually fires here.
        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessAttemptTimeoutSeconds.key())))
                .thenReturn("1");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.NotReady);

        // Zeroed so repeated polls within that 1s window don't each pay a real 10s sleep.
        ReflectionTestUtils.setField(InstanceBootGroupManagerImpl.ReadinessPollIntervalSeconds, "_value", 0L);
        try {
            manager.startInstanceBootGroup(group);
        } finally {
            ReflectionTestUtils.setField(InstanceBootGroupManagerImpl.ReadinessPollIntervalSeconds, "_value", null);
            // Only vm1 (tier 1) is ever started; tier 2 (vm2) is never reached because tier 1 halts.
            verify(userVmService, Mockito.times(1)).startVirtualMachine(any(), any());
            verify(userVmService).startVirtualMachine(vm1, null);
            verify(userVmDao, never()).findById(VM_ID_2);
        }
    }

    @Test
    public void testStopInstanceBootGroupStopsTiersInReverseOrder() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member1 = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        InstanceBootGroupMemberVO member2 = newMember(MEMBER_ID_2, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_2, 2);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member1, member2));

        UserVmVO vm1 = mock(UserVmVO.class);
        when(vm1.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm1);

        UserVmVO vm2 = mock(UserVmVO.class);
        when(vm2.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_2)).thenReturn(vm2);

        manager.stopInstanceBootGroup(group, false);

        InOrder inOrder = Mockito.inOrder(userVmService);
        inOrder.verify(userVmService).stopVirtualMachine(VM_ID_2, false);
        inOrder.verify(userVmService).stopVirtualMachine(VM_ID_1, false);
    }

    @Test
    public void testStopInstanceBootGroupSkipsAlreadyStoppedVm() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        manager.stopInstanceBootGroup(group, false);

        verify(userVmService, never()).stopVirtualMachine(anyLong(), any(Boolean.class));
    }

    @Test
    public void testStopInstanceBootGroupContinuesToNextTierAfterAFailure() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member1 = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        InstanceBootGroupMemberVO member2 = newMember(MEMBER_ID_2, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_2, 2);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member1, member2));

        UserVmVO vm1 = mock(UserVmVO.class);
        when(vm1.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm1);

        UserVmVO vm2 = mock(UserVmVO.class);
        when(vm2.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_2)).thenReturn(vm2);
        Mockito.doThrow(new CloudRuntimeException("stop failed")).when(userVmService).stopVirtualMachine(VM_ID_2, false);

        // Tier 2 (vm2) is stopped first (reverse order) and fails; tier 1 (vm1) must still be attempted
        // rather than the whole operation aborting, per stopInstanceBootGroup's documented contract.
        manager.stopInstanceBootGroup(group, false);

        verify(userVmService).stopVirtualMachine(VM_ID_2, false);
        verify(userVmService).stopVirtualMachine(VM_ID_1, false);
    }

    @Test
    public void testStopInstanceBootGroupToleratesNonPositiveConcurrency() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member1 = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        InstanceBootGroupMemberVO member2 = newMember(MEMBER_ID_2, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_2, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member1, member2));

        UserVmVO vm1 = mock(UserVmVO.class);
        when(vm1.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm1);
        UserVmVO vm2 = mock(UserVmVO.class);
        when(vm2.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_2)).thenReturn(vm2);

        ReflectionTestUtils.setField(InstanceBootGroupManagerImpl.ActionDispatchConcurrency, "_value", 0L);
        try {
            // Executors.newFixedThreadPool throws IllegalArgumentException for a non-positive pool
            // size; a misconfigured (<=0) concurrency setting must not be able to take down a stop.
            manager.stopInstanceBootGroup(group, false);
        } finally {
            ReflectionTestUtils.setField(InstanceBootGroupManagerImpl.ActionDispatchConcurrency, "_value", null);
        }

        verify(userVmService).stopVirtualMachine(VM_ID_1, false);
        verify(userVmService).stopVirtualMachine(VM_ID_2, false);
    }

    @Test
    public void testStopInstanceBootGroupPropagatesForcedFlag() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);

        manager.stopInstanceBootGroup(group, true);

        verify(userVmService).stopVirtualMachine(VM_ID_1, true);
    }

    /**
     * reboot shares a single lock acquisition across the stop+start sequence (so a second operation
     * can't slip into the gap between them), which means it drives both halves directly rather than
     * through the public start/stop methods -- verify the actual stop-then-start side effects instead.
     */
    @Test
    public void testRebootInstanceBootGroupCallsStopThenStart() throws Exception {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        // Running during the stop half, Stopped during the start half -- simulates the stop having
        // actually taken effect by the time reboot's start half checks the VM's state.
        when(vm.getState()).thenReturn(VirtualMachine.State.Running, VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.rebootInstanceBootGroup(group, false);

        InOrder inOrder = Mockito.inOrder(userVmService);
        inOrder.verify(userVmService).stopVirtualMachine(VM_ID_1, false);
        inOrder.verify(userVmService).startVirtualMachine(vm, null);
    }

    @Test
    public void testRebootInstanceBootGroupPropagatesForcedFlagToStop() {
        InstanceBootGroupVO group = newGroup(GROUP_ID, "group1");
        InstanceBootGroupMemberVO member = newMember(MEMBER_ID_1, GROUP_ID, InstanceBootGroupMember.MemberType.VirtualMachine, VM_ID_1, 1);
        when(instanceBootGroupMemberDao.listByBootGroupId(GROUP_ID)).thenReturn(List.of(member));

        UserVmVO vm = mock(UserVmVO.class);
        when(vm.getState()).thenReturn(VirtualMachine.State.Running, VirtualMachine.State.Stopped);
        when(userVmDao.findById(VM_ID_1)).thenReturn(vm);
        when(instanceBootGroupDetailsDao.getDetail(eq(GROUP_ID), eq(InstanceBootGroupManagerImpl.ReadinessInitialDelaySeconds.key())))
                .thenReturn("0");
        when(instanceBootGroupReadinessRuleService.evaluateVmReadiness(eq(GROUP_ID), eq(VM_ID_1), anyLong(), anyString(), any()))
                .thenReturn(InstanceBootGroupReadinessRule.Status.Ready);

        manager.rebootInstanceBootGroup(group, true);

        verify(userVmService).stopVirtualMachine(VM_ID_1, true);
        verify(userVmService, never()).stopVirtualMachine(VM_ID_1, false);
    }

    //
    // Configurable / ManagerBase plumbing
    //

    @Test
    public void testGetConfigKeysReturnsAllKeys() {
        ConfigKey<?>[] keys = manager.getConfigKeys();
        assertEquals(8, keys.length);
        assertTrue(Arrays.asList(keys).contains(InstanceBootGroupManagerImpl.ActionDispatchConcurrency));
    }

    @Test
    public void testGetConfigComponentName() {
        assertEquals("InstanceBootGroupManagerImpl", manager.getConfigComponentName());
    }

    @Test
    public void testConfigureReturnsTrue() throws Exception {
        assertTrue(manager.configure("InstanceBootGroupManagerImpl", Collections.emptyMap()));
    }
}
