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
package com.cloud.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import javax.inject.Inject;

import org.apache.cloudstack.engine.orchestration.service.VolumeOrchestrationService;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProviderManager;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.ha.dao.HAConfigDao;
import org.apache.cloudstack.managed.context.ManagedContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.mockito.quality.Strictness;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.agent.api.Command;
import com.cloud.alert.AlertManager;
import com.cloud.consoleproxy.ConsoleProxyManager;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.HostPodVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.HostPodDao;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.ha.HighAvailabilityManager.Step;
import com.cloud.ha.HighAvailabilityManager.WorkType;
import com.cloud.ha.dao.HighAvailabilityDao;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.network.VpcVirtualNetworkApplianceService;
import com.cloud.resource.ResourceManager;
import com.cloud.server.ManagementServer;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.StorageManager;
import com.cloud.storage.dao.GuestOSCategoryDao;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.secondary.SecondaryStorageVmManager;
import com.cloud.user.AccountManager;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.VMInstanceVO;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.PowerState;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.context.CallContext;
import org.springframework.test.util.ReflectionTestUtils;

@RunWith(MockitoJUnitRunner.class)
public class HighAvailabilityManagerImplTest {
    protected Logger logger = LogManager.getLogger(getClass());
    @Mock
    HighAvailabilityDao _haDao;
    @Mock
    VMInstanceDao _instanceDao;
    @Mock
    HostDao _hostDao;
    @Mock
    DataCenterDao _dcDao;
    @Mock
    HostPodDao _podDao;
    @Mock
    ClusterDetailsDao _clusterDetailsDao;
    @Mock
    ServiceOfferingDao _serviceOfferingDao;
    @Mock
    ManagedContext _managedContext;
    @Mock
    AgentManager _agentMgr;
    @Mock
    AlertManager _alertMgr;
    @Mock
    StorageManager _storageMgr;
    @Mock
    GuestOSDao _guestOSDao;
    @Mock
    GuestOSCategoryDao _guestOSCategoryDao;
    @Mock
    VirtualMachineManager _itMgr;
    @Mock
    AccountManager _accountMgr;
    @Mock
    ResourceManager _resourceMgr;
    @Mock
    ManagementServer _msServer;
    @Mock
    ConfigurationDao _configDao;
    @Mock
    HAConfigDao _haConfigDao;
    @Mock
    VolumeOrchestrationService volumeMgr;
    @Mock
    ConsoleProxyManager consoleProxyManager;
    @Mock
    SecondaryStorageVmManager secondaryStorageVmManager;
    @Mock
    HostVO hostVO;
    @Mock
    VolumeDao volumeDao;
    @Mock
    DataStoreProviderManager dataStoreProviderMgr;
    @Mock
    VpcVirtualNetworkApplianceService routerService;
    @Mock
    UserVmManager userVmManager;

    @Mock
    private HaWorkVO mockWork;

    HighAvailabilityManagerImpl highAvailabilityManager;
    HighAvailabilityManagerImpl highAvailabilityManagerSpy;
    static Method processWorkMethod = null;

    @BeforeClass
    public static void initOnce() {
        try {
            processWorkMethod = HighAvailabilityManagerImpl.class.getDeclaredMethod("processWork", HaWorkVO.class);
            processWorkMethod.setAccessible(true);
        } catch (NoSuchMethodException e) {
        }
    }

    @Before
    public void setup() throws IllegalArgumentException,
            IllegalAccessException, NoSuchFieldException, SecurityException {
        highAvailabilityManager = new HighAvailabilityManagerImpl();
        for (Field injectField : HighAvailabilityManagerImpl.class.getDeclaredFields()) {
            if (injectField.isAnnotationPresent(Inject.class)) {
                injectField.setAccessible(true);
                injectField.set(highAvailabilityManager, this.getClass().getDeclaredField(injectField.getName()).get(this));
            } else if (injectField.getName().equals("_workers")) {
                injectField.setAccessible(true);
                for (Class<?> clz : HighAvailabilityManagerImpl.class.getDeclaredClasses()) {
                    if (clz.getName().equals("com.cloud.ha.HighAvailabilityManagerImpl$WorkerThread")) {
                        Object obj = Array.newInstance(clz, 0);
                        injectField.set(highAvailabilityManager, obj);
                    }
                }
            } else if (injectField.getName().equals("_maxRetries")) {
                injectField.setAccessible(true);
                injectField.set(highAvailabilityManager, 5);
            }
        }
        highAvailabilityManagerSpy = Mockito.spy(highAvailabilityManager);
    }

    @Test
    public void scheduleRestartForVmsOnHost() {
        Mockito.when(hostVO.getType()).thenReturn(Host.Type.Routing);
        Mockito.when(hostVO.getHypervisorType()).thenReturn(HypervisorType.KVM);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);
        Mockito.lenient().when(_instanceDao.listByHostId(42l)).thenReturn(Arrays.asList(Mockito.mock(VMInstanceVO.class)));
        Mockito.when(_podDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(HostPodVO.class));
        Mockito.when(_dcDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(DataCenterVO.class));

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        highAvailabilityManager.scheduleRestartForVmsOnHost(hostVO, true, HighAvailabilityManager.ReasonType.HostDown);
    }

    @Test
    public void scheduleRestartForVmsOnHostNotSupported() {
        Mockito.when(hostVO.getType()).thenReturn(Host.Type.Routing);
        Mockito.when(hostVO.getHypervisorType()).thenReturn(HypervisorType.VMware);

        highAvailabilityManager.scheduleRestartForVmsOnHost(hostVO, true, HighAvailabilityManager.ReasonType.HostDown);
    }

    @Test
    public void scheduleRestartForVmsOnHostHADisabled() {
        Mockito.when(hostVO.getType()).thenReturn(Host.Type.Routing);
        Mockito.when(hostVO.getHypervisorType()).thenReturn(HypervisorType.KVM);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        highAvailabilityManager.scheduleRestartForVmsOnHost(hostVO, true, HighAvailabilityManager.ReasonType.HostDown);
    }

    @Test
    public void scheduleRestartForVmsOnHostNonEmptyVMList() {
        Mockito.when(hostVO.getId()).thenReturn(1l);
        Mockito.when(hostVO.getType()).thenReturn(Host.Type.Routing);
        Mockito.when(hostVO.getHypervisorType()).thenReturn(HypervisorType.XenServer);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);
        List<VMInstanceVO> vms = new ArrayList<VMInstanceVO>();
        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vm1.getHostId()).thenReturn(1l);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.isHaEnabled()).thenReturn(true);
        vms.add(vm1);
        VMInstanceVO vm2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm2.getHostId()).thenReturn(1l);
        Mockito.when(vm2.getType()).thenReturn(VirtualMachine.Type.DomainRouter);
        Mockito.when(vm2.isHaEnabled()).thenReturn(true);
        Mockito.when(vm2.getDataCenterId()).thenReturn(1L);
        vms.add(vm2);
        Mockito.when(_instanceDao.listByHostId(Mockito.anyLong())).thenReturn(vms);
        Mockito.when(_instanceDao.findByUuid(vm1.getUuid())).thenReturn(vm1);
        Mockito.when(_instanceDao.findByUuid(vm2.getUuid())).thenReturn(vm2);
        Mockito.when(_podDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(HostPodVO.class));
        Mockito.when(_dcDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(DataCenterVO.class));
        Mockito.when(_haDao.findPreviousHA(Mockito.anyLong())).thenReturn(Arrays.asList(Mockito.mock(HaWorkVO.class)));
        Mockito.when(_haDao.persist((HaWorkVO)Mockito.any())).thenReturn(Mockito.mock(HaWorkVO.class));

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        highAvailabilityManager.scheduleRestartForVmsOnHost(hostVO, true, HighAvailabilityManager.ReasonType.HostDown);
    }

    @Test
    public void scheduleRestartHADisabled() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        highAvailabilityManager.scheduleRestart(vm, true);
    }

    @Test
    public void scheduleRestartHostNotSupported() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(vm.getHostId()).thenReturn(1L);
        Mockito.when(vm.getHypervisorType()).thenReturn(HypervisorType.VMware);

        highAvailabilityManager.scheduleRestart(vm, true);
    }

    @Test
    public void scheduleStop() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(vm.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.when(_haDao.hasBeenScheduled(vm.getId(), WorkType.Stop)).thenReturn(false);
        Mockito.when(_haDao.persist((HaWorkVO)Mockito.any())).thenReturn(Mockito.mock(HaWorkVO.class));

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        assertTrue(highAvailabilityManager.scheduleStop(vm, 1L, WorkType.Stop));
    }

    @Test
    public void scheduleStopHADisabled() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(_haDao.hasBeenScheduled(vm.getId(), WorkType.Stop)).thenReturn(false);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        assertFalse(highAvailabilityManager.scheduleStop(vm, 1L, WorkType.Stop));
    }

    @Test
    public void scheduleMigration() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(vm.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.when(vm.getHostId()).thenReturn(1L);

        Mockito.when(_haDao.persist((HaWorkVO) Mockito.any())).thenAnswer(invocation -> {
            HaWorkVO haWork = invocation.getArgument(0);
            ReflectionTestUtils.setField(haWork, "id", 1L);
            return haWork;
        });

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        assertTrue(highAvailabilityManager.scheduleMigration(vm));
    }

    @Test
    public void scheduleMigrationHADisabled() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        assertFalse(highAvailabilityManager.scheduleMigration(vm));
    }

    @Test
    public void scheduleDestroy() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(vm.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.when(_haDao.persist((HaWorkVO)Mockito.any())).thenReturn(Mockito.mock(HaWorkVO.class));

        assertTrue(highAvailabilityManager.scheduleDestroy(vm, 1L, HighAvailabilityManager.ReasonType.HostMaintenance));
    }

    @Test
    public void scheduleDestroyHADisabled() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        assertFalse(highAvailabilityManager.scheduleDestroy(vm, 1L, HighAvailabilityManager.ReasonType.HostMaintenance));
    }

    @Test
    public void investigateHostStatusSuccess() {
        Mockito.when(_hostDao.findById(Mockito.anyLong())).thenReturn(hostVO);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);
        // Set the list of investigators, CheckOnAgentInvestigator suffices for now
        Investigator investigator = Mockito.mock(CheckOnAgentInvestigator.class);
        List<Investigator> investigators = new ArrayList<Investigator>();
        investigators.add(investigator);
        highAvailabilityManager.setInvestigators(investigators);
        // Mock isAgentAlive to return host status as Down
        Mockito.when(investigator.getHostAgentStatus(hostVO)).thenReturn(Status.Down);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        assertTrue(highAvailabilityManager.investigate(1l) == Status.Down);
    }

    @Test
    public void investigateHostStatusFailure() {
        Mockito.when(_hostDao.findById(Mockito.anyLong())).thenReturn(hostVO);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);
        // Set the list of investigators, CheckOnAgentInvestigator suffices for now
        // Also no need to mock isAgentAlive() as actual implementation returns null
        Investigator investigator = Mockito.mock(CheckOnAgentInvestigator.class);
        List<Investigator> investigators = new ArrayList<Investigator>();
        investigators.add(investigator);
        highAvailabilityManager.setInvestigators(investigators);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);

        assertNull(highAvailabilityManager.investigate(1l));
    }

    @Test
    public void investigateHostStatusHADisabled() {
        Mockito.when(_hostDao.findById(Mockito.anyLong())).thenReturn(hostVO);
        Mockito.when(hostVO.getDataCenterId()).thenReturn(1L);

        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(false);

        assertTrue(highAvailabilityManager.investigate(1L) == Status.Alert);
    }

    private void processWorkWithRetryCount(int count, Step expectedStep) {
        assertNotNull(processWorkMethod);
        HaWorkVO work = new HaWorkVO(1l, VirtualMachine.Type.User, WorkType.Migration, Step.Scheduled, 1l, VirtualMachine.State.Running, count, 12345678l, null);
        Mockito.doReturn(12345678l).when(highAvailabilityManagerSpy).migrate(work);
        try {
            processWorkMethod.invoke(highAvailabilityManagerSpy, work);
        } catch (IllegalAccessException e) {
            logger.info("[ignored] expected IllegalAccessException caught: " + e.getLocalizedMessage());
        } catch (IllegalArgumentException e) {
            logger.info("[ignored] expected IllegalArgumentException caught: " + e.getLocalizedMessage());
        } catch (InvocationTargetException e) {
            logger.info("[ignored] expected InvocationTargetException caught: " + e.getLocalizedMessage());
        }
        assertTrue(work.getStep() == expectedStep);
    }

    @Test
    public void processWorkRecordsCurrentVmStateWhenRestartThrows() throws Exception {
        assertNotNull(processWorkMethod);
        HaWorkVO work = new HaWorkVO(1L, VirtualMachine.Type.User, WorkType.HA, Step.Scheduled, 1L, VirtualMachine.State.Running, 0, 17L, null);
        Field workIdField = HaWorkVO.class.getDeclaredField("id");
        workIdField.setAccessible(true);
        workIdField.set(work, 1L);
        ConfigKey<Boolean> haEnabled = Mockito.mock(ConfigKey.class);
        highAvailabilityManager.VmHaEnabled = haEnabled;
        Mockito.when(highAvailabilityManager.VmHaEnabled.valueIn(1L)).thenReturn(true);
        VMInstanceVO vmBeforeAttempt = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vmBeforeAttempt.getId()).thenReturn(1L);
        Mockito.when(vmBeforeAttempt.getDataCenterId()).thenReturn(1L);
        VMInstanceVO vmAfterAttempt = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vmAfterAttempt.getUpdated()).thenReturn(20L);
        Mockito.when(vmAfterAttempt.getState()).thenReturn(VirtualMachine.State.Stopped);
        Mockito.when(_instanceDao.findById(1L)).thenReturn(vmBeforeAttempt, vmAfterAttempt);
        Mockito.doThrow(new CloudRuntimeException("failed to start")).when(highAvailabilityManagerSpy).restart(work);

        processWorkMethod.invoke(highAvailabilityManagerSpy, work);

        assertEquals(Step.Scheduled, work.getStep());
        assertEquals(20L, work.getUpdateTime());
        assertEquals(VirtualMachine.State.Stopped, work.getPreviousState());
    }

    @Test
    public void processWorkWithRetryCountExceeded() {
        processWorkWithRetryCount(5, Step.Done); // max retry count is 5
    }

    @Test
    public void processWorkWithRetryCountNotExceeded() {
        processWorkWithRetryCount(3, Step.Scheduled);
    }

    @Test
    public void testCheckAndCancelWorkIfNeeded_Success() {
        Mockito.when(mockWork.getStep()).thenReturn(Step.Investigating);
        Mockito.when(mockWork.getReasonType()).thenReturn(HighAvailabilityManager.ReasonType.HostMaintenance);
        Mockito.when(mockWork.getHostId()).thenReturn(1L);
        Mockito.doReturn(Status.Up).when(highAvailabilityManagerSpy).investigate(1L);
        Mockito.doNothing().when(mockWork).setStep(Step.Cancelled);
        boolean result = highAvailabilityManagerSpy.checkAndCancelWorkIfNeeded(mockWork);
        assertTrue(result);
        Mockito.verify(mockWork).setStep(Step.Cancelled);
    }

    @Test
    public void testCheckAndCancelWorkIfNeeded_StepNotInvestigating() {
        Mockito.when(mockWork.getStep()).thenReturn(Step.Cancelled);
        boolean result = highAvailabilityManagerSpy.checkAndCancelWorkIfNeeded(mockWork);
        assertFalse(result);
        Mockito.verify(mockWork, Mockito.never()).setStep(Mockito.any());
    }

    private void runInvalidReasonCheckAndCancelWorkIfNeeded(HighAvailabilityManager.ReasonType reasonType) {
        Mockito.when(mockWork.getStep()).thenReturn(Step.Investigating);
        Mockito.when(mockWork.getReasonType()).thenReturn(reasonType);
        boolean result = highAvailabilityManagerSpy.checkAndCancelWorkIfNeeded(mockWork);
        assertFalse(result);
        Mockito.verify(mockWork, Mockito.never()).setStep(Mockito.any());
    }

    @Test
    public void testCheckAndCancelWorkIfNeeded_InvalidReasonType() {
        runInvalidReasonCheckAndCancelWorkIfNeeded(HighAvailabilityManager.ReasonType.Unknown);
    }

    @Test
    public void testCheckAndCancelWorkIfNeeded_NullReasonType() {
        runInvalidReasonCheckAndCancelWorkIfNeeded(null);
    }

    @Test
    public void testCheckAndCancelWorkIfNeeded_HostStatusNotUp() {
        Mockito.when(mockWork.getStep()).thenReturn(Step.Investigating);
        Mockito.when(mockWork.getReasonType()).thenReturn(HighAvailabilityManager.ReasonType.HostDown);
        Mockito.when(mockWork.getHostId()).thenReturn(1L);
        Mockito.doReturn(Status.Down).when(highAvailabilityManagerSpy).investigate(1L);
        boolean result = highAvailabilityManagerSpy.checkAndCancelWorkIfNeeded(mockWork);
        assertFalse(result);
        Mockito.verify(mockWork, Mockito.never()).setStep(Mockito.any());
    }

    private static final long VM_ID = 21L;
    private static final long DESTINATION_ID = 2L;
    private static final long SOURCE_ID = 3L;
    private static final long UPDATED = 9L;
    private static final long RESTART_RETRY_SECONDS = 600;
    private static final long INVESTIGATE_RETRY_SECONDS = 60;
    private static final String VM_UUID = "vm-uuid";

    private VMInstanceVO haInstance;
    private HostVO destinationHost;
    private Investigator otherInvestigator;
    private FenceBuilder fencer;

    private HostVO routingHost(long id, Status status, HypervisorType hypervisorType) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.lenient().when(host.getId()).thenReturn(id);
        Mockito.lenient().when(host.getStatus()).thenReturn(status);
        Mockito.lenient().when(host.getState()).thenReturn(status);
        Mockito.lenient().when(host.getHypervisorType()).thenReturn(hypervisorType);
        Mockito.lenient().when(_hostDao.findById(id)).thenReturn(host);
        return host;
    }

    private HaWorkVO restartOfAnInstance(VirtualMachine.State state, HypervisorType hypervisorType, Status destinationStatus)
            throws Exception {
        haInstance = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(haInstance.getId()).thenReturn(VM_ID);
        Mockito.lenient().when(haInstance.getUuid()).thenReturn(VM_UUID);
        Mockito.lenient().when(haInstance.getInstanceName()).thenReturn("i-2-21-VM");
        Mockito.lenient().when(haInstance.getState()).thenReturn(state);
        Mockito.lenient().when(haInstance.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.lenient().when(haInstance.getHostId()).thenReturn(DESTINATION_ID);
        Mockito.lenient().when(haInstance.getUpdated()).thenReturn(UPDATED);
        Mockito.lenient().when(haInstance.getHypervisorType()).thenReturn(hypervisorType);
        Mockito.lenient().when(haInstance.isHaEnabled()).thenReturn(true);
        Mockito.lenient().when(_itMgr.findById(VM_ID)).thenReturn(haInstance);

        destinationHost = routingHost(DESTINATION_ID, destinationStatus, hypervisorType);
        Mockito.lenient().when(_dcDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(DataCenterVO.class));
        Mockito.lenient().when(_podDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(HostPodVO.class));

        CheckOnAgentInvestigator checkOnAgent = new CheckOnAgentInvestigator();
        checkOnAgent._agentMgr = _agentMgr;
        otherInvestigator = Mockito.mock(Investigator.class);
        Mockito.lenient().when(otherInvestigator.isVmAlive(Mockito.any(), Mockito.any())).thenThrow(new Investigator.UnknownVM());
        highAvailabilityManager.setInvestigators(Arrays.asList(checkOnAgent, otherInvestigator));
        fencer = Mockito.mock(FenceBuilder.class);
        Mockito.lenient().when(fencer.fenceOff(Mockito.any(), Mockito.any())).thenReturn(false);
        highAvailabilityManager.setFenceBuilders(Arrays.asList(fencer));
        ReflectionTestUtils.setField(highAvailabilityManager, "_restartRetryInterval", (int) RESTART_RETRY_SECONDS);
        ReflectionTestUtils.setField(highAvailabilityManager, "_investigateRetryInterval", (int) INVESTIGATE_RETRY_SECONDS);

        HaWorkVO work = new HaWorkVO(VM_ID, VirtualMachine.Type.User, WorkType.HA, Step.Investigating, DESTINATION_ID, state, 0, UPDATED, null);
        ReflectionTestUtils.setField(work, "id", 1L);
        return work;
    }

    private void hostAnswers(long hostId, PowerState state, boolean confirmedNotRunning) throws Exception {
        CheckVirtualMachineAnswer answer = new CheckVirtualMachineAnswer(new CheckVirtualMachineCommand("i-2-21-VM"), state, null);
        if (confirmedNotRunning) {
            answer.setConfirmedNotRunning(Boolean.TRUE);
        }
        Mockito.when(_agentMgr.send(Mockito.eq(hostId), Mockito.any(Command.class))).thenReturn(answer);
    }

    private void hostIsUnreachable(long hostId) throws Exception {
        Mockito.when(_agentMgr.send(Mockito.eq(hostId), Mockito.any(Command.class))).thenThrow(new AgentUnavailableException(hostId));
    }

    private void otherInvestigatorFindsItAliveOn(HostVO host) throws Exception {
        Mockito.lenient().doReturn(true).when(otherInvestigator).isVmAlive(Mockito.any(), Mockito.eq(host));
    }

    private void fencerFences(HostVO host) {
        Mockito.lenient().doReturn(true).when(fencer).fenceOff(Mockito.any(), Mockito.eq(host));
    }

    private Long restart(HaWorkVO work) throws Exception {
        VMInstanceVO started = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(started.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.lenient().when(started.getHostId()).thenReturn(4L);
        Mockito.lenient().when(_instanceDao.findById(VM_ID)).thenReturn(started);
        Mockito.lenient().when(volumeMgr.canVmRestartOnAnotherServer(VM_ID)).thenReturn(true);
        try (MockedStatic<CallContext> callContext = Mockito.mockStatic(CallContext.class,
                Mockito.withSettings().strictness(Strictness.LENIENT))) {
            CallContext context = Mockito.mock(CallContext.class);
            callContext.when(CallContext::current).thenReturn(context);
            callContext.when(() -> CallContext.register(ArgumentMatchers.eq(context), Mockito.any())).thenReturn(context);
            return highAvailabilityManager.restart(work);
        }
    }

    private void assertStoppedAndStartedElsewhere(HaWorkVO work, Long nextTry) throws Exception {
        assertNull(nextTry);
        assertEquals(Step.Scheduled, work.getStep());
        Mockito.verify(_itMgr).advanceStop(VM_UUID, true);
        Mockito.verify(userVmManager).startVirtualMachineForHA(Mockito.eq(haInstance), Mockito.any(), Mockito.isNull());
    }

    private void assertNothingStoppedAndWorkEnded(Long nextTry) throws Exception {
        Mockito.verify(_itMgr, Mockito.never()).advanceStop(Mockito.anyString(), Mockito.anyBoolean());
        Mockito.verifyNoInteractions(userVmManager);
        assertNull(nextTry);
    }

    private void assertNothingStoppedAndTriedAgain(HaWorkVO work, Long nextTry, long afterSeconds) throws Exception {
        Mockito.verify(_itMgr, Mockito.never()).advanceStop(Mockito.anyString(), Mockito.anyBoolean());
        Mockito.verifyNoInteractions(userVmManager);
        assertNotNull(nextTry);
        long expected = (System.currentTimeMillis() >> 10) + afterSeconds;
        assertTrue("next try " + nextTry + ", expected about " + expected, Math.abs(expected - nextTry) <= 5);
        assertEquals(Step.Investigating, work.getStep());
    }

    private void verifyAlert() {
        Mockito.verify(_alertMgr).sendAlert(Mockito.eq(AlertManager.AlertType.ALERT_TYPE_USERVM), Mockito.anyLong(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString());
    }

    @Test
    public void unknownAnswerOfAPausedDestinationStopsNothing() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.KVM, Status.Up);
        hostAnswers(DESTINATION_ID, PowerState.PowerUnknown, false);
        otherInvestigatorFindsItAliveOn(destinationHost);

        assertNothingStoppedAndWorkEnded(restart(work));
    }

    @Test
    public void unknownAnswerFromEveryInvestigatorAndNoFenceStopsNothing() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.KVM, Status.Up);
        hostAnswers(DESTINATION_ID, PowerState.PowerUnknown, false);

        assertNothingStoppedAndTriedAgain(work, restart(work), RESTART_RETRY_SECONDS);

        Mockito.verify(fencer).fenceOff(haInstance, destinationHost);
        verifyAlert();
    }

    private HostVO sourceHost;

    private HaWorkVO restartOfAMigratingInstanceWithAFencedDestination(Status sourceStatus) throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.KVM, Status.Down);
        sourceHost = routingHost(SOURCE_ID, sourceStatus, HypervisorType.KVM);
        Mockito.lenient().when(haInstance.getLastHostId()).thenReturn(SOURCE_ID);
        hostIsUnreachable(DESTINATION_ID);
        fencerFences(destinationHost);
        return work;
    }

    private void removeDestinationHost() {
        Mockito.when(destinationHost.getRemoved()).thenReturn(new Date());
        Mockito.when(_hostDao.findById(DESTINATION_ID)).thenReturn(null);
        Mockito.when(_hostDao.findByIdIncludingRemoved(DESTINATION_ID)).thenReturn(destinationHost);
    }

    @Test
    public void deadDestinationDoesNotStopAnInstanceThatRunsOnItsSource() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        hostAnswers(SOURCE_ID, PowerState.PowerOn, false);

        assertNothingStoppedAndWorkEnded(restart(work));
    }

    @Test
    public void removedDestinationDoesNotStopAnInstanceThatRunsOnItsSource() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        removeDestinationHost();
        hostAnswers(SOURCE_ID, PowerState.PowerOn, false);

        assertNothingStoppedAndWorkEnded(restart(work));
    }

    @Test
    public void removedDestinationIsStoppedWhenTheSourceDoesNotRunTheInstance() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        removeDestinationHost();
        hostAnswers(SOURCE_ID, PowerState.PowerOff, true);

        assertNull(restart(work));

        Mockito.verify(_itMgr).advanceStop(VM_UUID, true);
        Mockito.verify(userVmManager).startVirtualMachineForHA(Mockito.eq(haInstance), Mockito.any(), Mockito.isNull());
    }

    @Test
    public void instanceIsStoppedWhenBothHostsDoNotRunIt() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.KVM, Status.Up);
        sourceHost = routingHost(SOURCE_ID, Status.Up, HypervisorType.KVM);
        Mockito.when(haInstance.getLastHostId()).thenReturn(SOURCE_ID);
        hostAnswers(DESTINATION_ID, PowerState.PowerOff, true);
        hostAnswers(SOURCE_ID, PowerState.PowerOff, true);

        assertStoppedAndStartedElsewhere(work, restart(work));

        Mockito.verifyNoInteractions(fencer);
    }

    @Test
    public void unknownSourceStopsNothing() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        hostIsUnreachable(SOURCE_ID);

        assertNothingStoppedAndTriedAgain(work, restart(work), RESTART_RETRY_SECONDS);

        Mockito.verify(fencer).fenceOff(haInstance, sourceHost);
        verifyAlert();
    }

    @Test
    public void removedSourceStopsNothing() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        Mockito.when(_hostDao.findById(SOURCE_ID)).thenReturn(null);

        assertNothingStoppedAndTriedAgain(work, restart(work), RESTART_RETRY_SECONDS);

        verifyAlert();
    }

    @Test
    public void instanceWithoutALastHostIsNotStopped() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Up);
        Mockito.when(haInstance.getLastHostId()).thenReturn(null);

        assertNothingStoppedAndTriedAgain(work, restart(work), RESTART_RETRY_SECONDS);

        verifyAlert();
    }

    @Test
    public void aliveOnASourceThatIsNotUpIsTriedAgain() throws Exception {
        HaWorkVO work = restartOfAMigratingInstanceWithAFencedDestination(Status.Disconnected);
        hostIsUnreachable(SOURCE_ID);
        otherInvestigatorFindsItAliveOn(sourceHost);

        assertNothingStoppedAndTriedAgain(work, restart(work), INVESTIGATE_RETRY_SECONDS);
    }

    private void assertSourceIsNotAsked(HaWorkVO work) throws Exception {
        assertStoppedAndStartedElsewhere(work, restart(work));

        Mockito.verify(_hostDao, Mockito.never()).findById(SOURCE_ID);
        Mockito.verify(_agentMgr, Mockito.never()).send(Mockito.eq(SOURCE_ID), Mockito.any(Command.class));
    }

    @Test
    public void sourceIsNotAskedForARunningInstance() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Running, HypervisorType.KVM, Status.Down);
        Mockito.lenient().when(haInstance.getLastHostId()).thenReturn(SOURCE_ID);
        hostIsUnreachable(DESTINATION_ID);
        fencerFences(destinationHost);

        assertSourceIsNotAsked(work);
    }

    @Test
    public void sourceIsNotAskedOnAnotherHypervisor() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.XenServer, Status.Up);
        Mockito.lenient().when(haInstance.getLastHostId()).thenReturn(SOURCE_ID);
        hostAnswers(DESTINATION_ID, PowerState.PowerOff, false);

        assertSourceIsNotAsked(work);
    }

    @Test
    public void sourceThatIsTheDestinationIsNotAskedTwice() throws Exception {
        HaWorkVO work = restartOfAnInstance(VirtualMachine.State.Migrating, HypervisorType.KVM, Status.Up);
        Mockito.when(haInstance.getLastHostId()).thenReturn(DESTINATION_ID);
        hostAnswers(DESTINATION_ID, PowerState.PowerOff, true);

        assertStoppedAndStartedElsewhere(work, restart(work));

        Mockito.verify(_agentMgr).send(Mockito.eq(DESTINATION_ID), Mockito.any(Command.class));
    }
}
