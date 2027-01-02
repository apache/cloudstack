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

package com.cloud.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;

import com.cloud.agent.api.UnmanageInstanceAnswer;
import com.cloud.agent.api.UnmanageInstanceCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.api.ApiDBUtils;
import com.cloud.event.ActionEventUtils;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.ha.HighAvailabilityManager;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.Networks;
import com.cloud.resource.ResourceManager;
import com.cloud.storage.clvm.ClvmPoolManager;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.ca.CAManager;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.engine.orchestration.service.VolumeOrchestrationService;
import org.apache.cloudstack.engine.subsystem.api.storage.StoragePoolAllocator;
import org.apache.cloudstack.framework.ca.Certificate;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.impl.ConfigDepotImpl;
import org.apache.cloudstack.framework.extensions.dao.ExtensionDetailsDao;
import org.apache.cloudstack.framework.extensions.manager.ExtensionsManager;
import org.apache.cloudstack.framework.extensions.vo.ExtensionDetailsVO;
import org.apache.cloudstack.framework.jobs.AsyncJobExecutionContext;
import org.apache.cloudstack.framework.jobs.dao.VmWorkJobDao;
import org.apache.cloudstack.framework.jobs.impl.VmWorkJobVO;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.commons.collections.MapUtils;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.mockito.stubbing.Answer;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.exception.OperationCancelledException;
import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.PrepareExternalProvisioningAnswer;
import com.cloud.agent.api.RebootCommand;
import com.cloud.agent.api.StartCommand;
import com.cloud.agent.api.StopAnswer;
import com.cloud.agent.api.StopCommand;
import com.cloud.agent.api.routing.NetworkElementCommand;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.alert.AlertManager;
import com.cloud.api.query.dao.UserVmJoinDao;
import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.ClusterDetailsVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.Pod;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.deploy.DataCenterDeployment;
import com.cloud.deploy.DeployDestination;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.deploy.DeploymentPlanner;
import com.cloud.deploy.DeploymentPlanner.ExcludeList;
import com.cloud.deploy.DeploymentPlanningManager;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.hypervisor.HypervisorGuruManager;
import com.cloud.network.NetworkService;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.vpc.VpcVO;
import com.cloud.network.vpc.dao.VpcDao;
import com.cloud.offering.ServiceOffering;
import com.cloud.org.Cluster;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Storage;
import com.cloud.storage.StorageManager;
import com.cloud.storage.StoragePool;
import com.cloud.storage.StoragePoolHostVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.VMTemplateZoneVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.StoragePoolHostDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VMTemplateZoneDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.snapshot.SnapshotManager;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.User;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Journal;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.vm.VirtualMachine.State;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.class)
public class VirtualMachineManagerImplTest {

    @Spy
    @InjectMocks
    private VirtualMachineManagerImpl virtualMachineManagerImpl = new VirtualMachineManagerImpl();
    private static final Map<String, String> SYSTEM_VM_ACCESS_DETAILS = Map.of(NetworkElementCommand.ROUTER_IP, "169.254.3.4");
    @Mock
    private AgentManager agentManagerMock;
    @Mock
    private AlertManager alertManagerMock;
    @Mock
    private CAManager caManagerMock;
    @Mock
    private Certificate certificateMock;
    @Mock
    private VMInstanceDao vmInstanceDaoMock;
    @Mock
    private ServiceOfferingDao serviceOfferingDaoMock;
    @Mock
    private VolumeDao volumeDaoMock;
    @Mock
    private PrimaryDataStoreDao storagePoolDaoMock;
    @Mock
    private VMInstanceVO vmInstanceMock;
    @Mock
    private VmWorkJobDao _workJobDao;

    private long vmInstanceVoMockId = 1L;

    @Mock
    private ServiceOfferingVO serviceOfferingMock;

    @Mock
    private SnapshotManager snapshotManagerMock;

    @Mock
    private DiskOfferingVO diskOfferingMock;

    private long hostMockId = 1L;
    private long clusterMockId = 2L;
    private long zoneMockId = 3L;
    private final String vmMockUuid = UUID.randomUUID().toString();
    private final String hostUuid = UUID.randomUUID().toString();

    @Mock
    private HostVO hostMock;
    @Mock
    private DataCenterDeployment dataCenterDeploymentMock;

    @Mock
    private VirtualMachineProfile virtualMachineProfileMock;
    @Mock
    private StoragePoolVO storagePoolVoMock;
    private long storagePoolVoMockId = 11L;
    private long storagePoolVoMockClusterId = 234L;
    private String vmName = "vm1";

    @Mock
    private VolumeVO volumeVoMock;
    private long volumeMockId = 1111L;

    @Mock
    private StoragePoolHostDao storagePoolHostDaoMock;

    @Mock
    private StoragePoolAllocator storagePoolAllocatorMock;

    @Mock
    private DiskOfferingDao diskOfferingDaoMock;
    @Mock
    VMTemplateDao templateDao;
    @Mock
    VMTemplateZoneDao templateZoneDao;

    @Mock
    private HostDao hostDaoMock;
    @Mock
    private UserVmJoinDao userVmJoinDaoMock;
    @Mock
    private UserVmDao userVmDaoMock;
    @Mock
    private UserVmVO userVmMock;
    @Mock
    private NetworkDao networkDao;
    @Mock
    private VolumeOrchestrationService volumeOrchestrationServiceMock;
    @Mock
    private NetworkOrchestrationService networkOrchestrationServiceMock;
    @Mock
    private AccountDao accountDao;
    @Mock
    private DomainDao domainDao;
    @Mock
    private DataCenterDao dcDao;
    @Mock
    private VpcDao vpcDao;
    @Mock
    private EntityManager _entityMgr;
    @Mock
    private ResourceManager _resourceMgr;
    @Mock
    private DeploymentPlanningManager _dpMgr;
    @Mock
    private HypervisorGuruManager _hvGuruMgr;
    @Mock
    private ClusterDao clusterDao;
    @Mock
    private ClusterDetailsDao _clusterDetailsDao;
    @Mock
    private VMInstanceDetailsDao vmInstanceDetailsDao;
    @Mock
    private ItWorkDao _workDao;
    @Mock
    protected StateMachine2<State, VirtualMachine.Event, VirtualMachine> _stateMachine;
    @Mock
    ExtensionsManager extensionsManager;
    @Mock
    ExtensionDetailsDao extensionDetailsDao;
    @Mock
    NicDao _nicsDao;
    @Mock
    HostDetailsDao hostDetailsDao;
    @Mock
    NetworkService networkService;
    @Mock
    NetworkModel networkModel;
    @Mock
    VolumeDataFactory volumeDataFactoryMock;
    @Mock
    StorageManager storageManager;
    @Mock
    private HighAvailabilityManager _haMgr;
    @Mock
    VirtualMachineGuru guru;

    private ConfigDepotImpl configDepotImpl;
    private boolean updatedConfigKeyDepot = false;

    @Before
    public void setup() {
        ReflectionTestUtils.getField(VirtualMachineManager.VmMetadataManufacturer, "s_depot");
        virtualMachineManagerImpl.setHostAllocators(new ArrayList<>());

        when(vmInstanceMock.getName()).thenReturn(vmName);
        when(vmInstanceMock.getId()).thenReturn(vmInstanceVoMockId);
        when(vmInstanceMock.getServiceOfferingId()).thenReturn(2L);
        when(hostMock.getId()).thenReturn(hostMockId);
        when(dataCenterDeploymentMock.getHostId()).thenReturn(hostMockId);
        when(dataCenterDeploymentMock.getClusterId()).thenReturn(clusterMockId);

        when(hostMock.getDataCenterId()).thenReturn(zoneMockId);
        when(hostDaoMock.findById(any())).thenReturn(hostMock);

        when(userVmJoinDaoMock.searchByIds(any())).thenReturn(new ArrayList<>());
        when(userVmDaoMock.findById(any())).thenReturn(userVmMock);

        Mockito.doReturn(vmInstanceVoMockId).when(virtualMachineProfileMock).getId();

        Mockito.doReturn(storagePoolVoMockId).when(storagePoolVoMock).getId();

        Mockito.doReturn(volumeMockId).when(volumeVoMock).getId();
        Mockito.doReturn(storagePoolVoMockId).when(volumeVoMock).getPoolId();

        Mockito.doReturn(volumeVoMock).when(volumeDaoMock).findById(volumeMockId);
        Mockito.doReturn(storagePoolVoMock).when(storagePoolDaoMock).findById(storagePoolVoMockId);

        ArrayList<StoragePoolAllocator> storagePoolAllocators = new ArrayList<>();
        storagePoolAllocators.add(storagePoolAllocatorMock);
        virtualMachineManagerImpl.setStoragePoolAllocators(storagePoolAllocators);
    }

    @After
    public void cleanup() {
        if (updatedConfigKeyDepot) {
            ReflectionTestUtils.setField(VirtualMachineManager.VmMetadataManufacturer, "s_depot", configDepotImpl);
        }
    }

    private ClvmPoolManager injectMockedClvmPoolManager() {
        ClvmPoolManager clvmPoolManagerMock = mock(ClvmPoolManager.class);
        ReflectionTestUtils.setField(virtualMachineManagerImpl, "clvmPoolManager", clvmPoolManagerMock);
        return clvmPoolManagerMock;
    }

    private Method getUpdateClvmLockHostForVmVolumesMethod() throws NoSuchMethodException {
        Method method = VirtualMachineManagerImpl.class.getDeclaredMethod(
            "updateClvmLockHostForVmVolumes", long.class, long.class);
        method.setAccessible(true);
        return method;
    }

    @Test
    public void testaddHostIpToCertDetailsIfConfigAllows() {
        Host vmHost = mock(Host.class);
        ConfigKey testConfig = mock(ConfigKey.class);

        Long dataCenterId = 5L;
        String hostIp = "1.1.1.1";
        String routerIp = "2.2.2.2";
        Map<String, String> ipAddresses = new HashMap<>();
        ipAddresses.put(NetworkElementCommand.ROUTER_IP, routerIp);

        when(testConfig.valueIn(dataCenterId)).thenReturn(true);
        when(vmHost.getDataCenterId()).thenReturn(dataCenterId);
        when(vmHost.getPrivateIpAddress()).thenReturn(hostIp);

        virtualMachineManagerImpl.addHostIpToCertDetailsIfConfigAllows(vmHost, ipAddresses, testConfig);
        assertTrue(ipAddresses.containsKey(NetworkElementCommand.HYPERVISOR_HOST_PRIVATE_IP));
        assertEquals(hostIp, ipAddresses.get(NetworkElementCommand.HYPERVISOR_HOST_PRIVATE_IP));
        assertTrue(ipAddresses.containsKey(NetworkElementCommand.ROUTER_IP));
        assertEquals(routerIp, ipAddresses.get(NetworkElementCommand.ROUTER_IP));
    }

    @Test
    public void testaddHostIpToCertDetailsIfConfigAllowsWhenConfigFalse() {
        Host vmHost = mock(Host.class);
        ConfigKey testConfig = mock(ConfigKey.class);

        Long dataCenterId = 5L;
        String hostIp = "1.1.1.1";
        String routerIp = "2.2.2.2";
        Map<String, String> ipAddresses = new HashMap<>();
        ipAddresses.put(NetworkElementCommand.ROUTER_IP, routerIp);

        when(testConfig.valueIn(dataCenterId)).thenReturn(false);
        when(vmHost.getDataCenterId()).thenReturn(dataCenterId);

        virtualMachineManagerImpl.addHostIpToCertDetailsIfConfigAllows(vmHost, ipAddresses, testConfig);
        assertFalse(ipAddresses.containsKey(NetworkElementCommand.HYPERVISOR_HOST_PRIVATE_IP));
        assertTrue(ipAddresses.containsKey(NetworkElementCommand.ROUTER_IP));
        assertEquals(routerIp, ipAddresses.get(NetworkElementCommand.ROUTER_IP));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testScaleVM3() throws Exception {
        DeploymentPlanner.ExcludeList excludeHostList = new DeploymentPlanner.ExcludeList();
        virtualMachineManagerImpl.findHostAndMigrate(vmInstanceMock.getUuid(), 2l, null, excludeHostList);
    }

    @Test
    public void testSendStopWithOkAnswer() throws Exception {
        VirtualMachineGuru guru = mock(VirtualMachineGuru.class);
        VirtualMachine vm = mock(VirtualMachine.class);
        VirtualMachineProfile profile = mock(VirtualMachineProfile.class);
        StopAnswer answer = new StopAnswer(new StopCommand(vm, false, false), "ok", true);
        when(profile.getVirtualMachine()).thenReturn(vm);
        when(vm.getHostId()).thenReturn(1L);
        when(agentManagerMock.send(anyLong(), (Command)any())).thenReturn(answer);

        Pair<Boolean, String> actual = virtualMachineManagerImpl.sendStop(guru, profile, false, false);

        Assert.assertTrue(actual.first());
    }

    @Test
    public void testSendStopWithFailAnswer() throws Exception {
        VirtualMachineGuru guru = mock(VirtualMachineGuru.class);
        VirtualMachine vm = mock(VirtualMachine.class);
        VirtualMachineProfile profile = mock(VirtualMachineProfile.class);
        StopAnswer answer = new StopAnswer(new StopCommand(vm, false, false), "fail", false);
        when(profile.getVirtualMachine()).thenReturn(vm);
        when(vm.getHostId()).thenReturn(1L);
        when(agentManagerMock.send(anyLong(), (Command)any())).thenReturn(answer);

        Pair<Boolean, String> actual = virtualMachineManagerImpl.sendStop(guru, profile, false, false);

        assertFalse(actual.first());
        Assert.assertEquals("fail", actual.second());
    }

    @Test
    public void testSendStopWithNullAnswer() throws Exception {
        VirtualMachineGuru guru = mock(VirtualMachineGuru.class);
        VirtualMachine vm = mock(VirtualMachine.class);
        VirtualMachineProfile profile = mock(VirtualMachineProfile.class);
        when(profile.getVirtualMachine()).thenReturn(vm);
        when(vm.getHostId()).thenReturn(1L);
        when(vm.getInstanceName()).thenReturn("test-vm");
        when(agentManagerMock.send(anyLong(), (Command)any())).thenReturn(null);

        Pair<Boolean, String> actual = virtualMachineManagerImpl.sendStop(guru, profile, false, false);

        assertFalse(actual.first());
        Assert.assertNotNull(actual.second());
    }

    @Test
    public void testExeceuteInSequence() {
        assertTrue(virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.XenServer) == false);
        assertTrue(virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.KVM) == false);
        assertTrue(virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.Ovm3) == VirtualMachineManager.ExecuteInSequence.value());
    }

    private void overrideDefaultConfigValue(final ConfigKey configKey, final String value) throws IllegalAccessException, NoSuchFieldException {
        final Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(configKey, value);
    }

    @Test
    public void testExeceuteInSequenceVmware() throws IllegalAccessException, NoSuchFieldException {
        overrideDefaultConfigValue(StorageManager.VmwareCreateCloneFull, "false");
        overrideDefaultConfigValue(StorageManager.VmwareAllowParallelExecution, "false");
        assertFalse("no full clones so no need to execute in sequence", virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.VMware));
        overrideDefaultConfigValue(StorageManager.VmwareCreateCloneFull, "true");
        overrideDefaultConfigValue(StorageManager.VmwareAllowParallelExecution, "false");
        assertTrue("full clones and no explicit parallel execution allowed, should execute in sequence", virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.VMware));
        overrideDefaultConfigValue(StorageManager.VmwareCreateCloneFull, "true");
        overrideDefaultConfigValue(StorageManager.VmwareAllowParallelExecution, "true");
        assertFalse("execute in sequence should not be needed as parallel is allowed", virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.VMware));
        overrideDefaultConfigValue(StorageManager.VmwareCreateCloneFull, "false");
        overrideDefaultConfigValue(StorageManager.VmwareAllowParallelExecution, "true");
        assertFalse("double reasons to allow parallel execution", virtualMachineManagerImpl.getExecuteInSequence(HypervisorType.VMware));
    }

    @Test
    public void testCheckIfCanUpgrade() throws Exception {
        when(vmInstanceMock.getState()).thenReturn(State.Stopped);
        when(serviceOfferingMock.isDynamic()).thenReturn(true);
        when(vmInstanceMock.getServiceOfferingId()).thenReturn(1l);

        ServiceOfferingVO mockCurrentServiceOffering = mock(ServiceOfferingVO.class);
        DiskOfferingVO mockCurrentDiskOffering = mock(DiskOfferingVO.class);

        when(serviceOfferingDaoMock.findByIdIncludingRemoved(anyLong(), anyLong())).thenReturn(mockCurrentServiceOffering);
        when(diskOfferingDaoMock.findByIdIncludingRemoved(anyLong())).thenReturn(mockCurrentDiskOffering);
        when(diskOfferingDaoMock.findById(anyLong())).thenReturn(diskOfferingMock);
        when(diskOfferingMock.isUseLocalStorage()).thenReturn(false);
        when(mockCurrentServiceOffering.isSystemUse()).thenReturn(true);
        when(serviceOfferingMock.isSystemUse()).thenReturn(true);
        String[] oldDOStorageTags = {"x","y"};
        String[] newDOStorageTags = {"z","x","y"};
        when(mockCurrentDiskOffering.getTagsArray()).thenReturn(oldDOStorageTags);
        when(diskOfferingMock.getTagsArray()).thenReturn(newDOStorageTags);

        virtualMachineManagerImpl.checkIfCanUpgrade(vmInstanceMock, serviceOfferingMock);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testCheckIfCanUpgradeFail() {
        when(serviceOfferingMock.getState()).thenReturn(ServiceOffering.State.Inactive);

        virtualMachineManagerImpl.checkIfCanUpgrade(vmInstanceMock, serviceOfferingMock);
    }

    @Test
    public void isStorageCrossClusterMigrationTestStorageTypeEqualsCluster() {
        Mockito.doReturn(2L).when(storagePoolVoMock).getClusterId();
        Mockito.doReturn(ScopeType.CLUSTER).when(storagePoolVoMock).getScope();

        boolean returnedValue = virtualMachineManagerImpl.isStorageCrossClusterMigration(1L, storagePoolVoMock);

        Assert.assertTrue(returnedValue);
    }

    @Test
    public void isStorageCrossClusterMigrationTestStorageSameCluster() {
        Mockito.doReturn(1L).when(storagePoolVoMock).getClusterId();
        Mockito.doReturn(ScopeType.CLUSTER).when(storagePoolVoMock).getScope();

        boolean returnedValue = virtualMachineManagerImpl.isStorageCrossClusterMigration(1L, storagePoolVoMock);

        assertFalse(returnedValue);
    }

    @Test
    public void isStorageCrossClusterMigrationTestStorageTypeEqualsZone() {
        Mockito.doReturn(ScopeType.ZONE).when(storagePoolVoMock).getScope();

        boolean returnedValue = virtualMachineManagerImpl.isStorageCrossClusterMigration(1L, storagePoolVoMock);

        assertFalse(returnedValue);
    }

    @Test
    public void executeManagedStorageChecksWhenTargetStoragePoolProvidedTestCurrentStoragePoolNotManaged() {
        Mockito.doReturn(false).when(storagePoolVoMock).isManaged();

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolProvided(storagePoolVoMock, volumeVoMock, Mockito.mock(StoragePoolVO.class));

        verify(storagePoolVoMock).isManaged();
        verify(storagePoolVoMock, Mockito.times(0)).getId();
    }

    @Test
    public void allowVolumeMigrationsForPowerFlexStorage() {
        Mockito.doReturn(true).when(storagePoolVoMock).isManaged();
        Mockito.doReturn(Storage.StoragePoolType.PowerFlex).when(storagePoolVoMock).getPoolType();

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolProvided(storagePoolVoMock, volumeVoMock, Mockito.mock(StoragePoolVO.class));

        verify(storagePoolVoMock).isManaged();
        verify(storagePoolVoMock, Mockito.times(0)).getId();
    }

    @Test
    public void executeManagedStorageChecksWhenTargetStoragePoolProvidedTestCurrentStoragePoolEqualsTargetPool() {
        Mockito.doReturn(true).when(storagePoolVoMock).isManaged();
        // return any storage type except powerflex/scaleio
        List<Storage.StoragePoolType> values = Arrays.asList(Storage.StoragePoolType.values());
        when(storagePoolVoMock.getPoolType()).thenAnswer((Answer<Storage.StoragePoolType>) invocation -> {
            List<Storage.StoragePoolType> filteredValues = values.stream().filter(v -> v != Storage.StoragePoolType.PowerFlex).collect(Collectors.toList());
            int randomIndex = new Random().nextInt(filteredValues.size());
            return filteredValues.get(randomIndex); });

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolProvided(storagePoolVoMock, volumeVoMock, storagePoolVoMock);

        verify(storagePoolVoMock).isManaged();
        verify(storagePoolVoMock, Mockito.times(2)).getId();
    }

    @Test(expected = CloudRuntimeException.class)
    public void executeManagedStorageChecksWhenTargetStoragePoolProvidedTestCurrentStoragePoolNotEqualsTargetPool() {
        Mockito.doReturn(true).when(storagePoolVoMock).isManaged();
        // return any storage type except powerflex/scaleio
        List<Storage.StoragePoolType> values = Arrays.asList(Storage.StoragePoolType.values());
        when(storagePoolVoMock.getPoolType()).thenAnswer((Answer<Storage.StoragePoolType>) invocation -> {
            List<Storage.StoragePoolType> filteredValues = values.stream().filter(v -> v != Storage.StoragePoolType.PowerFlex).collect(Collectors.toList());
            int randomIndex = new Random().nextInt(filteredValues.size());
            return filteredValues.get(randomIndex); });

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolProvided(storagePoolVoMock, volumeVoMock, Mockito.mock(StoragePoolVO.class));
    }

    @Test
    public void buildMapUsingUserInformationTestUserDefinedMigrationMapEmpty() {
        HashMap<Long, Long> userDefinedVolumeToStoragePoolMap = Mockito.spy(new HashMap<>());

        Map<Volume, StoragePool> volumeToPoolObjectMap = virtualMachineManagerImpl.buildMapUsingUserInformation(virtualMachineProfileMock, hostMock, userDefinedVolumeToStoragePoolMap);

        Assert.assertTrue(volumeToPoolObjectMap.isEmpty());

        verify(userDefinedVolumeToStoragePoolMap, times(0)).keySet();
    }

    @Test(expected = CloudRuntimeException.class)
    public void buildMapUsingUserInformationTestTargetHostDoesNotHaveAccessToPool() {
        HashMap<Long, Long> userDefinedVolumeToStoragePoolMap = new HashMap<>();
        userDefinedVolumeToStoragePoolMap.put(volumeMockId, storagePoolVoMockId);

        Mockito.doNothing().when(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolProvided(any(StoragePoolVO.class), any(VolumeVO.class), any(StoragePoolVO.class));
        Mockito.doReturn(null).when(storagePoolHostDaoMock).findByPoolHost(storagePoolVoMockId, hostMockId);

        virtualMachineManagerImpl.buildMapUsingUserInformation(virtualMachineProfileMock, hostMock, userDefinedVolumeToStoragePoolMap);

    }

    @Test
    public void buildMapUsingUserInformationTestTargetHostHasAccessToPool() {
        HashMap<Long, Long> userDefinedVolumeToStoragePoolMap = Mockito.spy(new HashMap<>());
        userDefinedVolumeToStoragePoolMap.put(volumeMockId, storagePoolVoMockId);

        Mockito.doNothing().when(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolProvided(any(StoragePoolVO.class), any(VolumeVO.class),
                any(StoragePoolVO.class));
        Mockito.doReturn(Mockito.mock(StoragePoolHostVO.class)).when(storagePoolHostDaoMock).findByPoolHost(storagePoolVoMockId, hostMockId);

        Map<Volume, StoragePool> volumeToPoolObjectMap = virtualMachineManagerImpl.buildMapUsingUserInformation(virtualMachineProfileMock, hostMock, userDefinedVolumeToStoragePoolMap);

        assertFalse(volumeToPoolObjectMap.isEmpty());
        assertEquals(storagePoolVoMock, volumeToPoolObjectMap.get(volumeVoMock));

        verify(userDefinedVolumeToStoragePoolMap, times(1)).keySet();
    }

    @Test
    public void findVolumesThatWereNotMappedByTheUserTest() {
        Map<Volume, StoragePool> volumeToStoragePoolObjectMap = Mockito.spy(new HashMap<>());
        volumeToStoragePoolObjectMap.put(volumeVoMock, storagePoolVoMock);

        Volume volumeVoMock2 = Mockito.mock(Volume.class);

        List<Volume> volumesOfVm = new ArrayList<>();
        volumesOfVm.add(volumeVoMock);
        volumesOfVm.add(volumeVoMock2);

        Mockito.doReturn(volumesOfVm).when(volumeDaoMock).findUsableVolumesForInstance(vmInstanceVoMockId);
        List<Volume> volumesNotMapped = virtualMachineManagerImpl.findVolumesThatWereNotMappedByTheUser(virtualMachineProfileMock, volumeToStoragePoolObjectMap);

        assertEquals(1, volumesNotMapped.size());
        assertEquals(volumeVoMock2, volumesNotMapped.get(0));
    }

    @Test
    public void executeManagedStorageChecksWhenTargetStoragePoolNotProvidedTestCurrentStoragePoolNotManaged() {
        Mockito.doReturn(false).when(storagePoolVoMock).isManaged();

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);

        verify(storagePoolVoMock).isManaged();
        verify(storagePoolHostDaoMock, Mockito.times(0)).findByPoolHost(anyLong(), anyLong());
    }

    @Test
    public void executeManagedStorageChecksWhenTargetStoragePoolNotProvidedTestCurrentStoragePoolManagedIsConnectedToHost() {
        Mockito.doReturn(true).when(storagePoolVoMock).isManaged();
        Mockito.doReturn(Mockito.mock(StoragePoolHostVO.class)).when(storagePoolHostDaoMock).findByPoolHost(storagePoolVoMockId, hostMockId);

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);

        verify(storagePoolVoMock).isManaged();
        verify(storagePoolHostDaoMock, Mockito.times(1)).findByPoolHost(storagePoolVoMockId, hostMockId);
    }

    @Test(expected = CloudRuntimeException.class)
    public void executeManagedStorageChecksWhenTargetStoragePoolNotProvidedTestCurrentStoragePoolManagedIsNotConnectedToHost() {
        Mockito.doReturn(true).when(storagePoolVoMock).isManaged();
        Mockito.doReturn(null).when(storagePoolHostDaoMock).findByPoolHost(storagePoolVoMockId, hostMockId);

        virtualMachineManagerImpl.executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
    }

    @Test
    public void getCandidateStoragePoolsToMigrateLocalVolumeTestLocalVolume() {
        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());

        Mockito.doReturn(true).when(storagePoolVoMock).isLocal();

        List<StoragePool> poolListMock = new ArrayList<>();
        poolListMock.add(storagePoolVoMock);

        Mockito.doReturn(poolListMock).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        List<StoragePool> poolList = virtualMachineManagerImpl.getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        assertEquals(1, poolList.size());
        assertEquals(storagePoolVoMock, poolList.get(0));
    }

    @Test
    public void getCandidateStoragePoolsToMigrateLocalVolumeTestCrossClusterMigration() {
        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());

        Mockito.doReturn(false).when(storagePoolVoMock).isLocal();

        List<StoragePool> poolListMock = new ArrayList<>();
        poolListMock.add(storagePoolVoMock);

        Mockito.doReturn(poolListMock).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        Mockito.doReturn(true).when(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);
        List<StoragePool> poolList = virtualMachineManagerImpl.getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        assertEquals(1, poolList.size());
        assertEquals(storagePoolVoMock, poolList.get(0));
    }

    @Test
    public void getCandidateStoragePoolsToMigrateLocalVolumeTestWithinClusterMigration() {
        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());

        Mockito.doReturn(false).when(storagePoolVoMock).isLocal();

        List<StoragePool> poolListMock = new ArrayList<>();
        poolListMock.add(storagePoolVoMock);

        Mockito.doReturn(poolListMock).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        Mockito.doReturn(false).when(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);
        List<StoragePool> poolList = virtualMachineManagerImpl.getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        Assert.assertTrue(poolList.isEmpty());
    }

    @Test
    public void getCandidateStoragePoolsToMigrateLocalVolumeTestMoreThanOneAllocator() {
        StoragePoolAllocator storagePoolAllocatorMock2 = Mockito.mock(StoragePoolAllocator.class);
        StoragePoolAllocator storagePoolAllocatorMock3 = Mockito.mock(StoragePoolAllocator.class);

        List<StoragePoolAllocator> storagePoolAllocatorsMock = new ArrayList<>();
        storagePoolAllocatorsMock.add(storagePoolAllocatorMock);
        storagePoolAllocatorsMock.add(storagePoolAllocatorMock2);
        storagePoolAllocatorsMock.add(storagePoolAllocatorMock3);

        virtualMachineManagerImpl.setStoragePoolAllocators(storagePoolAllocatorsMock);

        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());

        Mockito.doReturn(false).when(storagePoolVoMock).isLocal();

        List<StoragePool> poolListMock = new ArrayList<>();
        poolListMock.add(storagePoolVoMock);

        Mockito.doReturn(poolListMock).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        Mockito.doReturn(null).when(storagePoolAllocatorMock2).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        Mockito.doReturn(new ArrayList<>()).when(storagePoolAllocatorMock3).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));

        Mockito.doReturn(false).when(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);
        List<StoragePool> poolList = virtualMachineManagerImpl.getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        Assert.assertTrue(poolList.isEmpty());

        verify(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));
        verify(storagePoolAllocatorMock2).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));
        verify(storagePoolAllocatorMock3).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(StoragePoolAllocator.RETURN_UPTO_ALL));
    }

    @Test(expected = CloudRuntimeException.class)
    public void createVolumeToStoragePoolMappingIfPossibleTestNotStoragePoolsAvailable() {
        Mockito.doReturn(null).when(virtualMachineManagerImpl).getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        virtualMachineManagerImpl.createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, new HashMap<>(), volumeVoMock, storagePoolVoMock);
    }

    @Test
    public void createVolumeToStoragePoolMappingIfPossibleTestTargetHostAccessCurrentStoragePool() {
        List<StoragePool> storagePoolList = new ArrayList<>();
        storagePoolList.add(storagePoolVoMock);

        Mockito.doReturn(storagePoolList).when(virtualMachineManagerImpl).getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        HashMap<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();
        virtualMachineManagerImpl.createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock, storagePoolVoMock);

        Assert.assertTrue(volumeToPoolObjectMap.isEmpty());
    }

    @Test
    public void createVolumeToStoragePoolMappingIfPossibleTestTargetHostDoesNotAccessCurrentStoragePool() {
        StoragePoolVO storagePoolMockOther = Mockito.mock(StoragePoolVO.class);
        String storagePoolMockOtherUuid = "storagePoolMockOtherUuid";
        Mockito.doReturn(storagePoolMockOtherUuid).when(storagePoolMockOther).getUuid();
        Mockito.doReturn(storagePoolMockOther).when(storagePoolDaoMock).findByUuid(storagePoolMockOtherUuid);

        List<StoragePool> storagePoolList = new ArrayList<>();
        storagePoolList.add(storagePoolMockOther);

        Mockito.doReturn(storagePoolList).when(virtualMachineManagerImpl).getCandidateStoragePoolsToMigrateLocalVolume(virtualMachineProfileMock, dataCenterDeploymentMock, volumeVoMock);

        HashMap<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();
        virtualMachineManagerImpl.createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock, storagePoolVoMock);

        assertFalse(volumeToPoolObjectMap.isEmpty());
        assertEquals(storagePoolMockOther, volumeToPoolObjectMap.get(volumeVoMock));
    }

    @Test
    public void createStoragePoolMappingsForVolumesTestLocalStoragevolume() {
        ArrayList<Volume> allVolumes = new ArrayList<>();
        allVolumes.add(volumeVoMock);

        HashMap<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();

        Mockito.doReturn(ScopeType.HOST).when(storagePoolVoMock).getScope();
        Mockito.doNothing().when(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
        Mockito.doNothing().when(virtualMachineManagerImpl).createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock,
                storagePoolVoMock);

        virtualMachineManagerImpl.createStoragePoolMappingsForVolumes(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, allVolumes);

        Assert.assertTrue(volumeToPoolObjectMap.isEmpty());
        verify(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
        verify(virtualMachineManagerImpl).createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock, storagePoolVoMock);
    }

    @Test
    public void createStoragePoolMappingsForVolumesTestCrossCluterMigration() {
        ArrayList<Volume> allVolumes = new ArrayList<>();
        allVolumes.add(volumeVoMock);

        HashMap<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();

        Mockito.doReturn(ScopeType.CLUSTER).when(storagePoolVoMock).getScope();
        Mockito.doNothing().when(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
        Mockito.doNothing().when(virtualMachineManagerImpl).createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock, storagePoolVoMock);
        Mockito.doReturn(true).when(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);

        virtualMachineManagerImpl.createStoragePoolMappingsForVolumes(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, allVolumes);

        Assert.assertTrue(volumeToPoolObjectMap.isEmpty());
        verify(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
        verify(virtualMachineManagerImpl).createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock, storagePoolVoMock);
        verify(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);
    }

    @Test
    public void createStoragePoolMappingsForVolumesTestNotCrossCluterMigrationWithClusterStorage() {
        ArrayList<Volume> allVolumes = new ArrayList<>();
        allVolumes.add(volumeVoMock);

        HashMap<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();

        Mockito.doReturn(ScopeType.CLUSTER).when(storagePoolVoMock).getScope();
        Mockito.doNothing().when(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(any(), any(), any());
        Mockito.doReturn(false).when(virtualMachineManagerImpl).isStorageCrossClusterMigration(anyLong(), any());

        virtualMachineManagerImpl.createStoragePoolMappingsForVolumes(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, allVolumes);

        assertFalse(volumeToPoolObjectMap.isEmpty());
        assertEquals(storagePoolVoMock, volumeToPoolObjectMap.get(volumeVoMock));

        verify(virtualMachineManagerImpl).executeManagedStorageChecksWhenTargetStoragePoolNotProvided(hostMock, storagePoolVoMock, volumeVoMock);
        verify(virtualMachineManagerImpl).isStorageCrossClusterMigration(clusterMockId, storagePoolVoMock);
        verify(virtualMachineManagerImpl, Mockito.times(0)).createVolumeToStoragePoolMappingIfPossible(virtualMachineProfileMock, dataCenterDeploymentMock, volumeToPoolObjectMap, volumeVoMock,
                storagePoolVoMock);
    }

    @Test
    public void createMappingVolumeAndStoragePoolTest() {
        Map<Volume, StoragePool> volumeToPoolObjectMap = new HashMap<>();
        List<Volume> volumesNotMapped = new ArrayList<>();

        Mockito.doReturn(volumeToPoolObjectMap).when(virtualMachineManagerImpl).buildMapUsingUserInformation(Mockito.eq(virtualMachineProfileMock), Mockito.eq(hostMock),
                Mockito.anyMap());

        Mockito.doReturn(volumesNotMapped).when(virtualMachineManagerImpl).findVolumesThatWereNotMappedByTheUser(virtualMachineProfileMock, volumeToPoolObjectMap);
        Mockito.doNothing().when(virtualMachineManagerImpl).createStoragePoolMappingsForVolumes(Mockito.eq(virtualMachineProfileMock),
                any(DataCenterDeployment.class), Mockito.eq(volumeToPoolObjectMap), Mockito.eq(volumesNotMapped));

        Map<Volume, StoragePool> mappingVolumeAndStoragePool = virtualMachineManagerImpl.createMappingVolumeAndStoragePool(virtualMachineProfileMock, hostMock, new HashMap<>());

        assertEquals(mappingVolumeAndStoragePool, volumeToPoolObjectMap);

        InOrder inOrder = Mockito.inOrder(virtualMachineManagerImpl);
        inOrder.verify(virtualMachineManagerImpl).buildMapUsingUserInformation(Mockito.eq(virtualMachineProfileMock), Mockito.eq(hostMock), Mockito.anyMap());
        inOrder.verify(virtualMachineManagerImpl).findVolumesThatWereNotMappedByTheUser(virtualMachineProfileMock, volumeToPoolObjectMap);
        inOrder.verify(virtualMachineManagerImpl).createStoragePoolMappingsForVolumes(Mockito.eq(virtualMachineProfileMock),
                any(DataCenterDeployment.class), Mockito.eq(volumeToPoolObjectMap), Mockito.eq(volumesNotMapped));
    }

    @Test
    public void matchesOfSorts() {
        List<String> nothing = null;
        List<String> empty = new ArrayList<>();
        List<String> tag = Arrays.asList("bla");
        List<String> tags = Arrays.asList("bla", "blob");
        List<String> others = Arrays.asList("bla", "blieb");
        List<String> three = Arrays.asList("bla", "blob", "blieb");

        // single match
        assertTrue(VirtualMachineManagerImpl.matches(tag,tags));
        assertTrue(VirtualMachineManagerImpl.matches(tag,others));

        // no requirements
        assertTrue(VirtualMachineManagerImpl.matches(nothing,tags));
        assertTrue(VirtualMachineManagerImpl.matches(empty,tag));

        // mis(sing)match
        assertFalse(VirtualMachineManagerImpl.matches(tags,tag));
        assertFalse(VirtualMachineManagerImpl.matches(tag,nothing));
        assertFalse(VirtualMachineManagerImpl.matches(tag,empty));

        // disjunct sets
        assertFalse(VirtualMachineManagerImpl.matches(tags,others));
        assertFalse(VirtualMachineManagerImpl.matches(others,tags));

        // everything matches the larger set
        assertTrue(VirtualMachineManagerImpl.matches(nothing,three));
        assertTrue(VirtualMachineManagerImpl.matches(empty,three));
        assertTrue(VirtualMachineManagerImpl.matches(tag,three));
        assertTrue(VirtualMachineManagerImpl.matches(tags,three));
        assertTrue(VirtualMachineManagerImpl.matches(others,three));
    }

    @Test
    public void isRootVolumeOnLocalStorageTestOnLocal() {
        prepareAndTestIsRootVolumeOnLocalStorage(ScopeType.HOST, true);
    }

    @Test
    public void isRootVolumeOnLocalStorageTestCluster() {
        prepareAndTestIsRootVolumeOnLocalStorage(ScopeType.CLUSTER, false);
    }

    @Test
    public void isRootVolumeOnLocalStorageTestZone() {
        prepareAndTestIsRootVolumeOnLocalStorage(ScopeType.ZONE, false);
    }

    private void prepareAndTestIsRootVolumeOnLocalStorage(ScopeType scope, boolean expected) {
        StoragePoolVO storagePoolVoMock = Mockito.mock(StoragePoolVO.class);
        Mockito.doReturn(storagePoolVoMock).when(storagePoolDaoMock).findById(anyLong());
        Mockito.doReturn(scope).when(storagePoolVoMock).getScope();
        List<VolumeVO> mockedVolumes = new ArrayList<>();
        mockedVolumes.add(volumeVoMock);
        Mockito.doReturn(mockedVolumes).when(volumeDaoMock).findByInstanceAndType(anyLong(), any());

        boolean result = virtualMachineManagerImpl.isRootVolumeOnLocalStorage(0l);

        assertEquals(expected, result);
    }

    @Test
    public void checkIfNewOfferingStorageScopeMatchesStoragePoolTestLocalLocal() {
        prepareAndRunCheckIfNewOfferingStorageScopeMatchesStoragePool(true, true);
    }

    @Test
    public void checkIfNewOfferingStorageScopeMatchesStoragePoolTestSharedShared() {
        prepareAndRunCheckIfNewOfferingStorageScopeMatchesStoragePool(false, false);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void checkIfNewOfferingStorageScopeMatchesStoragePoolTestLocalShared() {
        prepareAndRunCheckIfNewOfferingStorageScopeMatchesStoragePool(true, false);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void checkIfNewOfferingStorageScopeMatchesStoragePoolTestSharedLocal() {
        prepareAndRunCheckIfNewOfferingStorageScopeMatchesStoragePool(false, true);
    }

    private void prepareAndRunCheckIfNewOfferingStorageScopeMatchesStoragePool(boolean isRootOnLocal, boolean isOfferingUsingLocal) {
        Mockito.doReturn(isRootOnLocal).when(virtualMachineManagerImpl).isRootVolumeOnLocalStorage(anyLong());
        Mockito.doReturn(isOfferingUsingLocal).when(diskOfferingMock).isUseLocalStorage();
        virtualMachineManagerImpl.checkIfNewOfferingStorageScopeMatchesStoragePool(vmInstanceMock, diskOfferingMock);
    }

    @Test
    public void checkIfTemplateNeededForCreatingVmVolumesExistingRootVolumes() {
        long vmId = 1L;
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(volumeDaoMock.findReadyRootVolumesByInstance(vmId)).thenReturn(List.of(Mockito.mock(VolumeVO.class)));
        virtualMachineManagerImpl.checkIfTemplateNeededForCreatingVmVolumes(vm);
    }

    @Test(expected = CloudRuntimeException.class)
    public void checkIfTemplateNeededForCreatingVmVolumesMissingTemplate() {
        long vmId = 1L;
        long templateId = 1L;
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getTemplateId()).thenReturn(templateId);
        Mockito.when(volumeDaoMock.findReadyRootVolumesByInstance(vmId)).thenReturn(null);
        Mockito.when(templateDao.findById(templateId)).thenReturn(null);
        virtualMachineManagerImpl.checkIfTemplateNeededForCreatingVmVolumes(vm);
    }

    @Test(expected = CloudRuntimeException.class)
    public void checkIfTemplateNeededForCreatingVmVolumesMissingZoneTemplate() {
        long vmId = 1L;
        long templateId = 1L;
        long dcId = 1L;
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getTemplateId()).thenReturn(templateId);
        Mockito.when(vm.getDataCenterId()).thenReturn(dcId);
        Mockito.when(volumeDaoMock.findReadyRootVolumesByInstance(vmId)).thenReturn(null);
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(vm.getId()).thenReturn(templateId);
        Mockito.when(templateDao.findById(templateId)).thenReturn(template);
        virtualMachineManagerImpl.checkIfTemplateNeededForCreatingVmVolumes(vm);
    }

    @Test
    public void checkIfTemplateNeededForCreatingVmVolumesTemplateAvailable() {
        long vmId = 1L;
        long templateId = 1L;
        long dcId = 1L;
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getTemplateId()).thenReturn(templateId);
        Mockito.when(vm.getDataCenterId()).thenReturn(dcId);
        Mockito.when(volumeDaoMock.findReadyRootVolumesByInstance(vmId)).thenReturn(new ArrayList<>());
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(template.getId()).thenReturn(templateId);
        Mockito.when(templateDao.findById(templateId)).thenReturn(template);
        Mockito.when(templateZoneDao.findByZoneTemplate(dcId, templateId)).thenReturn(Mockito.mock(VMTemplateZoneVO.class));
        virtualMachineManagerImpl.checkIfTemplateNeededForCreatingVmVolumes(vm);
    }

    @Test
    public void checkAndAttemptMigrateVmAcrossClusterNonValid() {
        // Below scenarios shouldn't result in VM migration

        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        virtualMachineManagerImpl.checkAndAttemptMigrateVmAcrossCluster(vm, 1L, new HashMap<>());

        Mockito.when(vm.getHypervisorType()).thenReturn(HypervisorType.VMware);
        Mockito.when(vm.getLastHostId()).thenReturn(null);
        virtualMachineManagerImpl.checkAndAttemptMigrateVmAcrossCluster(vm, 1L, new HashMap<>());

        Long destinationClusterId = 10L;
        Mockito.when(vm.getLastHostId()).thenReturn(1L);
        HostVO hostVO = Mockito.mock(HostVO.class);
        Mockito.when(hostVO.getClusterId()).thenReturn(destinationClusterId);
        Mockito.when(hostDaoMock.findById(1L)).thenReturn(hostVO);
        virtualMachineManagerImpl.checkAndAttemptMigrateVmAcrossCluster(vm, destinationClusterId, new HashMap<>());

        destinationClusterId = 20L;
        Map<Volume, StoragePool> map = new HashMap<>();
        StoragePool pool1 = Mockito.mock(StoragePool.class);
        Mockito.when(pool1.getClusterId()).thenReturn(10L);
        map.put(Mockito.mock(Volume.class), pool1);
        StoragePool pool2 = Mockito.mock(StoragePool.class);
        Mockito.when(pool2.getClusterId()).thenReturn(null);
        map.put(Mockito.mock(Volume.class), pool2);
        virtualMachineManagerImpl.checkAndAttemptMigrateVmAcrossCluster(vm, destinationClusterId, map);
    }

    @Test
    public void checkIfVmNetworkDetailsReturnedIsCorrect() {
        VMInstanceVO vm = new VMInstanceVO(1L, 1L, "VM1", "i-2-2-VM",
                VirtualMachine.Type.User, 1L, HypervisorType.KVM, 1L, 1L, 1L,
                1L, false, false);

        VirtualMachineTO vmTO = new VirtualMachineTO() {
        };
        UserVmJoinVO userVm = new UserVmJoinVO();
        NetworkVO networkVO = mock(NetworkVO.class);
        AccountVO accountVO = mock(AccountVO.class);
        DomainVO domainVO = mock(DomainVO.class);
        domainVO.setName("testDomain");
        DataCenterVO dataCenterVO = mock(DataCenterVO.class);
        VpcVO vpcVO = mock(VpcVO.class);

        networkVO.setAccountId(1L);
        networkVO.setName("testNet");
        networkVO.setVpcId(1L);

        accountVO.setAccountName("testAcc");

        vpcVO.setName("VPC1");


        List<UserVmJoinVO> userVms = List.of(userVm);
        Mockito.when(userVmJoinDaoMock.searchByIds(anyLong())).thenReturn(userVms);
        Mockito.when(networkDao.findById(anyLong())).thenReturn(networkVO);
        Mockito.when(accountDao.findById(anyLong())).thenReturn(accountVO);
        Mockito.when(domainDao.findById(anyLong())).thenReturn(domainVO);
        Mockito.when(dcDao.findById(anyLong())).thenReturn(dataCenterVO);
        Mockito.when(vpcDao.findById(anyLong())).thenReturn(vpcVO);
        Mockito.when(dataCenterVO.getId()).thenReturn(1L);
        when(accountVO.getId()).thenReturn(2L);
        Mockito.when(domainVO.getId()).thenReturn(3L);
        Mockito.when(vpcVO.getId()).thenReturn(4L);
        Mockito.when(networkVO.getId()).thenReturn(5L);
        virtualMachineManagerImpl.setVmNetworkDetails(vm, vmTO);
        assertEquals(1, vmTO.getNetworkIdToNetworkNameMap().size());
        assertEquals("D3-A2-Z1-V4-S5", vmTO.getNetworkIdToNetworkNameMap().get(5L));
    }

    @Test
    public void testOrchestrateStartNonNullPodId() throws Exception {
        VMInstanceVO vmInstance = new VMInstanceVO();
        ReflectionTestUtils.setField(vmInstance, "id", 1L);
        ReflectionTestUtils.setField(vmInstance, "accountId", 1L);
        ReflectionTestUtils.setField(vmInstance, "uuid", "vm-uuid");
        ReflectionTestUtils.setField(vmInstance, "serviceOfferingId", 2L);
        ReflectionTestUtils.setField(vmInstance, "instanceName", "myVm");
        ReflectionTestUtils.setField(vmInstance, "hostId", 2L);
        ReflectionTestUtils.setField(vmInstance, "type", VirtualMachine.Type.User);
        ReflectionTestUtils.setField(vmInstance, "dataCenterId", 1L);
        ReflectionTestUtils.setField(vmInstance, "hypervisorType", HypervisorType.KVM);

        VirtualMachineGuru vmGuru = mock(VirtualMachineGuru.class);

        User user = mock(User.class);

        Account account = mock(Account.class);
        Account owner = mock(Account.class);

        ReservationContext ctx = mock(ReservationContext.class);

        ItWorkVO work = mock(ItWorkVO.class);

        ServiceOfferingVO serviceOffering = mock(ServiceOfferingVO.class);

        VirtualMachineTemplate template = mock(VirtualMachineTemplate.class);
        when(template.isDeployAsIs()).thenReturn(false);

        DataCenterDeployment plan = mock(DataCenterDeployment.class);
        when(plan.getDataCenterId()).thenReturn(1L);
        when(plan.getPodId()).thenReturn(1L);

        Map<VirtualMachineProfile.Param, Object> params = new HashMap<>();

        DeploymentPlanner planner = mock(DeploymentPlanner.class);

        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstance);

        doReturn(vmGuru).when(virtualMachineManagerImpl).getVmGuru(vmInstance);

        Ternary<VMInstanceVO, ReservationContext, ItWorkVO> start = new Ternary<>(vmInstance, ctx, work);
        Mockito.doReturn(start).when(virtualMachineManagerImpl).changeToStartState(vmGuru, vmInstance, user, account, owner, serviceOffering, template);

        when(ctx.getJournal()).thenReturn(Mockito.mock(Journal.class));

        when(serviceOfferingDaoMock.findById(vmInstance.getId(), vmInstance.getServiceOfferingId())).thenReturn(serviceOffering);

        when(_entityMgr.findById(Account.class, vmInstance.getAccountId())).thenReturn(owner);
        when(_entityMgr.findByIdIncludingRemoved(VirtualMachineTemplate.class, vmInstance.getTemplateId())).thenReturn(template);

        Host destHost = mock(Host.class);
        Pod destPod = mock(Pod.class);
        DeployDestination dest = mock(DeployDestination.class);
        when(dest.getHost()).thenReturn(destHost);
        when(dest.getPod()).thenReturn(destPod);
        when(dest.getCluster()).thenReturn(mock(Cluster.class));
        when(destHost.getId()).thenReturn(1L);
        when(destPod.getId()).thenReturn(2L);
        when(_dpMgr.planDeployment(any(VirtualMachineProfileImpl.class), any(DataCenterDeployment.class), any(ExcludeList.class), any(DeploymentPlanner.class))).thenReturn(dest);

        doNothing().when(virtualMachineManagerImpl).checkIfTemplateNeededForCreatingVmVolumes(vmInstance);

        when(_workDao.updateStep(any(), any())).thenReturn(true);
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationRetry, new Pair(vmInstance.getHostId(), 1L), vmInstanceDaoMock)).thenThrow(new CloudRuntimeException("Error while transitioning"));
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationFailed, new Pair(vmInstance.getHostId(), null), vmInstanceDaoMock)).thenReturn(true);


        Cluster cluster = mock(Cluster.class);
        when(dest.getCluster()).thenReturn(cluster);
        ClusterDetailsVO cluster_detail_cpu = mock(ClusterDetailsVO.class);
        ClusterDetailsVO cluster_detail_ram = mock(ClusterDetailsVO.class);
        when(cluster.getId()).thenReturn(1L);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.CPU_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_cpu);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.MEMORY_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_ram);
        when(vmInstanceDetailsDao.findDetail(anyLong(), Mockito.anyString())).thenReturn(null);
        when(cluster_detail_cpu.getValue()).thenReturn("1.0");
        when(cluster_detail_ram.getValue()).thenReturn("1.0");
        doReturn(false).when(virtualMachineManagerImpl).areAllVolumesAllocated(Mockito.anyLong());

        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(account);
        when(callContext.getCallingUser()).thenReturn(user);
        try (MockedStatic<CallContext> ignored = Mockito.mockStatic(CallContext.class)) {
            when(CallContext.current()).thenReturn(callContext);

            try {
                virtualMachineManagerImpl.orchestrateStart("vm-uuid", params, plan, planner);
            } catch (CloudRuntimeException e) {
                assertEquals(e.getMessage(), "Error while transitioning");
            }
        }

        assertEquals(vmInstance.getPodIdToDeployIn(), (Long) destPod.getId());
    }

    @Test
    public void testOrchestrateStartNullPodId() throws Exception {
        VMInstanceVO vmInstance = new VMInstanceVO();
        ReflectionTestUtils.setField(vmInstance, "id", 1L);
        ReflectionTestUtils.setField(vmInstance, "accountId", 1L);
        ReflectionTestUtils.setField(vmInstance, "uuid", "vm-uuid");
        ReflectionTestUtils.setField(vmInstance, "serviceOfferingId", 2L);
        ReflectionTestUtils.setField(vmInstance, "instanceName", "myVm");
        ReflectionTestUtils.setField(vmInstance, "hostId", 2L);
        ReflectionTestUtils.setField(vmInstance, "type", VirtualMachine.Type.User);
        ReflectionTestUtils.setField(vmInstance, "dataCenterId", 1L);
        ReflectionTestUtils.setField(vmInstance, "hypervisorType", HypervisorType.KVM);

        VirtualMachineGuru vmGuru = mock(VirtualMachineGuru.class);

        User user = mock(User.class);

        Account account = mock(Account.class);
        Account owner = mock(Account.class);

        ReservationContext ctx = mock(ReservationContext.class);

        ItWorkVO work = mock(ItWorkVO.class);

        ServiceOfferingVO serviceOffering = mock(ServiceOfferingVO.class);

        VirtualMachineTemplate template = mock(VirtualMachineTemplate.class);
        when(template.isDeployAsIs()).thenReturn(false);

        DataCenterDeployment plan = mock(DataCenterDeployment.class);
        when(plan.getDataCenterId()).thenReturn(1L);
        when(plan.getPodId()).thenReturn(1L);

        Map<VirtualMachineProfile.Param, Object> params = new HashMap<>();

        DeploymentPlanner planner = mock(DeploymentPlanner.class);

        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstance);

        doReturn(vmGuru).when(virtualMachineManagerImpl).getVmGuru(vmInstance);

        Ternary<VMInstanceVO, ReservationContext, ItWorkVO> start = new Ternary<>(vmInstance, ctx, work);
        Mockito.doReturn(start).when(virtualMachineManagerImpl).changeToStartState(vmGuru, vmInstance, user, account, owner, serviceOffering, template);

        when(ctx.getJournal()).thenReturn(Mockito.mock(Journal.class));

        when(serviceOfferingDaoMock.findById(vmInstance.getId(), vmInstance.getServiceOfferingId())).thenReturn(serviceOffering);

        when(_entityMgr.findById(Account.class, vmInstance.getAccountId())).thenReturn(owner);
        when(_entityMgr.findByIdIncludingRemoved(VirtualMachineTemplate.class, vmInstance.getTemplateId())).thenReturn(template);

        Host destHost = mock(Host.class);
        Pod destPod = mock(Pod.class);
        DeployDestination dest = mock(DeployDestination.class);
        when(dest.getHost()).thenReturn(destHost);
        when(dest.getPod()).thenReturn(destPod);
        when(dest.getCluster()).thenReturn(mock(Cluster.class));
        when(destHost.getId()).thenReturn(1L);
        when(destPod.getId()).thenReturn(2L);
        when(_dpMgr.planDeployment(any(VirtualMachineProfileImpl.class), any(DataCenterDeployment.class), any(ExcludeList.class), any(DeploymentPlanner.class))).thenReturn(dest);

        doNothing().when(virtualMachineManagerImpl).checkIfTemplateNeededForCreatingVmVolumes(vmInstance);

        when(_workDao.updateStep(any(), any())).thenReturn(true);
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationRetry, new Pair(vmInstance.getHostId(), 1L), vmInstanceDaoMock)).thenThrow(new CloudRuntimeException("Error while transitioning"));
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationFailed, new Pair(vmInstance.getHostId(), null), vmInstanceDaoMock)).thenReturn(true);


        Cluster cluster = mock(Cluster.class);
        when(dest.getCluster()).thenReturn(cluster);
        ClusterDetailsVO cluster_detail_cpu = mock(ClusterDetailsVO.class);
        ClusterDetailsVO cluster_detail_ram = mock(ClusterDetailsVO.class);
        when(cluster.getId()).thenReturn(1L);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.CPU_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_cpu);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.MEMORY_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_ram);
        when(vmInstanceDetailsDao.findDetail(anyLong(), Mockito.anyString())).thenReturn(null);
        when(cluster_detail_cpu.getValue()).thenReturn("1.0");
        when(cluster_detail_ram.getValue()).thenReturn("1.0");
        doReturn(true).when(virtualMachineManagerImpl).areAllVolumesAllocated(Mockito.anyLong());

        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(account);
        when(callContext.getCallingUser()).thenReturn(user);
        try (MockedStatic<CallContext> ignored = Mockito.mockStatic(CallContext.class)) {
            when(CallContext.current()).thenReturn(callContext);

            try {
                virtualMachineManagerImpl.orchestrateStart("vm-uuid", params, plan, planner);
            } catch (CloudRuntimeException e) {
                assertEquals(e.getMessage(), "Error while transitioning");
            }
        }

        assertNull(vmInstance.getPodIdToDeployIn());
    }

    @Test
    public void testOrchestrateStartExcludesHostWithoutVlanFilteringForMultiNetworkNic() throws Exception {
        VMInstanceVO vmInstance = new VMInstanceVO();
        ReflectionTestUtils.setField(vmInstance, "id", 1L);
        ReflectionTestUtils.setField(vmInstance, "accountId", 1L);
        ReflectionTestUtils.setField(vmInstance, "uuid", "vm-uuid");
        ReflectionTestUtils.setField(vmInstance, "serviceOfferingId", 2L);
        ReflectionTestUtils.setField(vmInstance, "instanceName", "myVm");
        ReflectionTestUtils.setField(vmInstance, "hostId", 2L);
        ReflectionTestUtils.setField(vmInstance, "type", VirtualMachine.Type.User);
        ReflectionTestUtils.setField(vmInstance, "dataCenterId", 1L);
        ReflectionTestUtils.setField(vmInstance, "hypervisorType", HypervisorType.KVM);

        VirtualMachineGuru vmGuru = mock(VirtualMachineGuru.class);
        User user = mock(User.class);
        Account account = mock(Account.class);
        Account owner = mock(Account.class);
        ReservationContext ctx = mock(ReservationContext.class);
        ItWorkVO work = mock(ItWorkVO.class);
        ServiceOfferingVO serviceOffering = mock(ServiceOfferingVO.class);
        VirtualMachineTemplate template = mock(VirtualMachineTemplate.class);
        when(template.isDeployAsIs()).thenReturn(false);

        DataCenterDeployment plan = mock(DataCenterDeployment.class);
        when(plan.getDataCenterId()).thenReturn(1L);
        when(plan.getPodId()).thenReturn(1L);

        Map<VirtualMachineProfile.Param, Object> params = new HashMap<>();
        DeploymentPlanner planner = mock(DeploymentPlanner.class);

        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstance);
        doReturn(vmGuru).when(virtualMachineManagerImpl).getVmGuru(vmInstance);

        Ternary<VMInstanceVO, ReservationContext, ItWorkVO> start = new Ternary<>(vmInstance, ctx, work);
        Mockito.doReturn(start).when(virtualMachineManagerImpl).changeToStartState(vmGuru, vmInstance, user, account, owner, serviceOffering, template);

        when(ctx.getJournal()).thenReturn(Mockito.mock(Journal.class));
        when(serviceOfferingDaoMock.findById(vmInstance.getId(), vmInstance.getServiceOfferingId())).thenReturn(serviceOffering);
        when(_entityMgr.findById(Account.class, vmInstance.getAccountId())).thenReturn(owner);
        when(_entityMgr.findByIdIncludingRemoved(VirtualMachineTemplate.class, vmInstance.getTemplateId())).thenReturn(template);

        NicVO trunkNic = mock(NicVO.class);
        when(trunkNic.getMultiNetwork()).thenReturn(true);
        when(_nicsDao.listByVmId(vmInstance.getId())).thenReturn(java.util.Collections.singletonList(trunkNic));

        Host notReadyHost = mock(Host.class);
        when(notReadyHost.getId()).thenReturn(1L);
        when(hostDetailsDao.findDetail(1L, Host.HOST_VLAN_FILTERING_ENABLED)).thenReturn(null);

        Host readyHost = mock(Host.class);
        when(readyHost.getId()).thenReturn(2L);
        DetailVO readyDetail = mock(DetailVO.class);
        when(readyDetail.getValue()).thenReturn("true");
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_FILTERING_ENABLED)).thenReturn(readyDetail);

        Pod destPod = mock(Pod.class);
        when(destPod.getId()).thenReturn(2L);
        Cluster cluster = mock(Cluster.class);
        when(cluster.getId()).thenReturn(1L);

        DeployDestination notReadyDest = mock(DeployDestination.class);
        when(notReadyDest.getHost()).thenReturn(notReadyHost);

        DeployDestination readyDest = mock(DeployDestination.class);
        when(readyDest.getHost()).thenReturn(readyHost);
        when(readyDest.getPod()).thenReturn(destPod);
        when(readyDest.getCluster()).thenReturn(cluster);

        when(_dpMgr.planDeployment(any(VirtualMachineProfileImpl.class), any(DataCenterDeployment.class), any(ExcludeList.class), any(DeploymentPlanner.class)))
                .thenReturn(notReadyDest, readyDest);

        doNothing().when(virtualMachineManagerImpl).checkIfTemplateNeededForCreatingVmVolumes(vmInstance);

        when(_workDao.updateStep(any(), any())).thenReturn(true);
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationRetry, new Pair(vmInstance.getHostId(), 2L), vmInstanceDaoMock)).thenThrow(new CloudRuntimeException("Error while transitioning"));
        when(_stateMachine.transitTo(vmInstance, VirtualMachine.Event.OperationFailed, new Pair(vmInstance.getHostId(), null), vmInstanceDaoMock)).thenReturn(true);

        ClusterDetailsVO cluster_detail_cpu = mock(ClusterDetailsVO.class);
        ClusterDetailsVO cluster_detail_ram = mock(ClusterDetailsVO.class);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.CPU_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_cpu);
        when(_clusterDetailsDao.findDetail(1L, VmDetailConstants.MEMORY_OVER_COMMIT_RATIO)).thenReturn(cluster_detail_ram);
        when(vmInstanceDetailsDao.findDetail(anyLong(), Mockito.anyString())).thenReturn(null);
        when(cluster_detail_cpu.getValue()).thenReturn("1.0");
        when(cluster_detail_ram.getValue()).thenReturn("1.0");
        doReturn(false).when(virtualMachineManagerImpl).areAllVolumesAllocated(Mockito.anyLong());

        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(account);
        when(callContext.getCallingUser()).thenReturn(user);
        try (MockedStatic<CallContext> ignored = Mockito.mockStatic(CallContext.class)) {
            when(CallContext.current()).thenReturn(callContext);

            try {
                virtualMachineManagerImpl.orchestrateStart("vm-uuid", params, plan, planner);
            } catch (CloudRuntimeException e) {
                assertEquals(e.getMessage(), "Error while transitioning");
            }
        }

        // first attempt landed on the not-ready host and was excluded without ever touching state transition;
        // second attempt landed on the ready host and proceeded (reaching the same known stopping point as the
        // other orchestrateStart tests confirms execution got past the readiness check this time)
        verify(_dpMgr, Mockito.times(2)).planDeployment(any(VirtualMachineProfileImpl.class), any(DataCenterDeployment.class), any(ExcludeList.class), any(DeploymentPlanner.class));
        verify(_stateMachine, Mockito.never()).transitTo(vmInstance, VirtualMachine.Event.OperationRetry, new Pair(vmInstance.getHostId(), 1L), vmInstanceDaoMock);
        verify(hostDetailsDao, Mockito.atLeastOnce()).findDetail(2L, Host.HOST_VLAN_FILTERING_ENABLED);
        verify(_stateMachine, Mockito.atLeastOnce()).transitTo(vmInstance, VirtualMachine.Event.OperationRetry, new Pair(vmInstance.getHostId(), 2L), vmInstanceDaoMock);
        assertEquals(vmInstance.getPodIdToDeployIn(), (Long) destPod.getId());
    }

    private VMInstanceVO mockVmWithId(long id) {
        VMInstanceVO vm = mock(VMInstanceVO.class);
        when(vm.getId()).thenReturn(id);
        return vm;
    }

    private NicVO mockVlanNic(int vlan, boolean multiNetwork) {
        NicVO nic = mock(NicVO.class);
        when(nic.getBroadcastUri()).thenReturn(Networks.BroadcastDomainType.Vlan.toUri(vlan));
        when(nic.getMultiNetwork()).thenReturn(multiNetwork);
        return nic;
    }

    @Test
    public void vmNeedsPostMigrationVlanTrunkMembershipFalseWhenDestSupportsTrunkXml() {
        DetailVO trunkXmlSupported = mock(DetailVO.class);
        when(trunkXmlSupported.getValue()).thenReturn("true");
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_TRUNK_XML_SUPPORTED)).thenReturn(trunkXmlSupported);

        Assert.assertFalse(virtualMachineManagerImpl.vmNeedsPostMigrationVlanTrunkMembership(mockVmWithId(1L), 2L));
        verify(_nicsDao, Mockito.never()).listByVmId(anyLong());
    }

    @Test
    public void vmNeedsPostMigrationVlanTrunkMembershipTrueForTrunkNicOnNonTrunkXmlDest() {
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_TRUNK_XML_SUPPORTED)).thenReturn(null);
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_FILTERING_ENABLED)).thenReturn(null);
        NicVO trunkNic = mockVlanNic(100, true);
        when(_nicsDao.listByVmId(1L)).thenReturn(java.util.Collections.singletonList(trunkNic));

        Assert.assertTrue(virtualMachineManagerImpl.vmNeedsPostMigrationVlanTrunkMembership(mockVmWithId(1L), 2L));
    }

    @Test
    public void vmNeedsPostMigrationVlanTrunkMembershipFalseForOrdinaryNicWithoutVlanFilteringDest() {
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_TRUNK_XML_SUPPORTED)).thenReturn(null);
        when(hostDetailsDao.findDetail(2L, Host.HOST_VLAN_FILTERING_ENABLED)).thenReturn(null);
        NicVO ordinaryNic = mockVlanNic(100, false);
        when(_nicsDao.listByVmId(1L)).thenReturn(java.util.Collections.singletonList(ordinaryNic));

        Assert.assertFalse(virtualMachineManagerImpl.vmNeedsPostMigrationVlanTrunkMembership(mockVmWithId(1L), 2L));
    }

    @Test
    public void testIsDiskOfferingSuitableForVmSuccess() {
        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());
        List<StoragePool> poolListMock = new ArrayList<>();
        poolListMock.add(storagePoolVoMock);
        Mockito.doReturn(poolListMock).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(1));
        boolean result = virtualMachineManagerImpl.isDiskOfferingSuitableForVm(vmInstanceMock, virtualMachineProfileMock, 1L, 1L, 1L, 1L);
        assertTrue(result);
    }

    @Test
    public void testIsDiskOfferingSuitableForVmNegative() {
        Mockito.doReturn(Mockito.mock(DiskOfferingVO.class)).when(diskOfferingDaoMock).findById(anyLong());
        Mockito.doReturn(new ArrayList<>()).when(storagePoolAllocatorMock).allocateToPool(any(DiskProfile.class), any(VirtualMachineProfile.class), any(DeploymentPlan.class),
                any(ExcludeList.class), Mockito.eq(1));
        boolean result = virtualMachineManagerImpl.isDiskOfferingSuitableForVm(vmInstanceMock, virtualMachineProfileMock, 1L, 1L, 1L, 1L);
        assertFalse(result);
    }

    @Test
    public void testGetDiskOfferingSuitabilityForVm() {
        Mockito.doReturn(vmInstanceMock).when(vmInstanceDaoMock).findById(1L);
        Mockito.when(vmInstanceMock.getHostId()).thenReturn(1L);
        Mockito.doReturn(hostMock).when(hostDaoMock).findById(1L);
        Mockito.when(hostMock.getClusterId()).thenReturn(1L);
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getPodId()).thenReturn(1L);
        Mockito.doReturn(cluster).when(clusterDao).findById(1L);
        List<Long> diskOfferingIds = List.of(1L, 2L);
        Mockito.doReturn(false).when(virtualMachineManagerImpl)
                .isDiskOfferingSuitableForVm(eq(vmInstanceMock), any(VirtualMachineProfile.class),
                        eq(1L), eq(1L), eq(1L), eq(1L));
        Mockito.doReturn(true).when(virtualMachineManagerImpl)
                .isDiskOfferingSuitableForVm(eq(vmInstanceMock), any(VirtualMachineProfile.class),
                        eq(1L), eq(1L), eq(1L), eq(2L));
        Map<Long, Boolean> result = virtualMachineManagerImpl.getDiskOfferingSuitabilityForVm(1L, diskOfferingIds);
        assertTrue(MapUtils.isNotEmpty(result));
        assertEquals(2, result.keySet().size());
        assertFalse(result.get(1L));
        assertTrue(result.get(2L));
    }

    private void overrideVmMetadataConfigValue(final String manufacturer, final String product) {
        ConfigKey configKey = VirtualMachineManager.VmMetadataManufacturer;
        this.configDepotImpl = (ConfigDepotImpl)ReflectionTestUtils.getField(configKey, "s_depot");
        ConfigDepotImpl configDepot = Mockito.mock(ConfigDepotImpl.class);
        Mockito.when(configDepot.getConfigStringValue(Mockito.eq(configKey.key()),
                Mockito.eq(ConfigKey.Scope.Zone), Mockito.anyLong())).thenReturn(manufacturer);
        Mockito.when(configDepot.getConfigStringValue(Mockito.eq(VirtualMachineManager.VmMetadataProductName.key()),
                Mockito.eq(ConfigKey.Scope.Zone), Mockito.anyLong())).thenReturn(product);
        ReflectionTestUtils.setField(configKey, "s_depot", configDepot);
        updatedConfigKeyDepot = true;
    }

    private Pair<VirtualMachineTO, VMInstanceVO> getDummyVmTOAndVm() {
        VirtualMachineTO virtualMachineTO = new VirtualMachineTO(1L, "VM", VirtualMachine.Type.User, 1,
                1000, 256, 512, VirtualMachineTemplate.BootloaderType.HVM, "OS",
                false, false, "Pass");
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getDataCenterId()).thenReturn(1L);
        Mockito.when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        return new Pair<>(virtualMachineTO, vm);
    }

    @Test
    public void testUpdateVmMetadataManufacturerAndProductDefaultManufacturer() {
        overrideVmMetadataConfigValue("", "");
        Pair<VirtualMachineTO, VMInstanceVO> pair = getDummyVmTOAndVm();
        VirtualMachineTO to = pair.first();
        virtualMachineManagerImpl.updateVmMetadataManufacturerAndProduct(to, pair.second());
        Assert.assertEquals(VirtualMachineManager.VmMetadataManufacturer.defaultValue(), to.getMetadataManufacturer());
    }

    @Test
    public void testUpdateVmMetadataManufacturerAndProductCustomManufacturerDefaultProduct() {
        String manufacturer = "Custom";
        overrideVmMetadataConfigValue(manufacturer, "");
        Pair<VirtualMachineTO, VMInstanceVO> pair = getDummyVmTOAndVm();
        VirtualMachineTO to = pair.first();
        virtualMachineManagerImpl.updateVmMetadataManufacturerAndProduct(to, pair.second());
        Assert.assertEquals(manufacturer, to.getMetadataManufacturer());
        Assert.assertEquals("CloudStack KVM Hypervisor", to.getMetadataProductName());
    }

    @Test
    public void testUpdateVmMetadataManufacturerAndProductCustomManufacturer() {
        String manufacturer = UUID.randomUUID().toString();
        String product = UUID.randomUUID().toString();
        overrideVmMetadataConfigValue(manufacturer, product);
        Pair<VirtualMachineTO, VMInstanceVO> pair = getDummyVmTOAndVm();
        VirtualMachineTO to = pair.first();
        virtualMachineManagerImpl.updateVmMetadataManufacturerAndProduct(to, pair.second());
        Assert.assertEquals(manufacturer, to.getMetadataManufacturer());
        Assert.assertEquals(product, to.getMetadataProductName());
    }

    private Host stubCertificateIssuing() throws Exception {
        when(caManagerMock.issueCertificate(any(), any(), any(), any(), any())).thenReturn(certificateMock);
        return mock(Host.class);
    }

    @Test
    public void provisionSystemVmCertificateDeploysOnce() throws Exception {
        Host vmHost = stubCertificateIssuing();
        when(caManagerMock.deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS)).thenReturn(true);

        virtualMachineManagerImpl.provisionSystemVmCertificate(vmInstanceMock, vmHost, SYSTEM_VM_ACCESS_DETAILS, SYSTEM_VM_ACCESS_DETAILS);

        Mockito.verify(caManagerMock, times(1)).deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS);
    }

    @Test
    public void provisionSystemVmCertificateRetriesFailedDeployment() throws Exception {
        Host vmHost = stubCertificateIssuing();
        when(caManagerMock.deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS)).thenReturn(false, true);

        virtualMachineManagerImpl.provisionSystemVmCertificate(vmInstanceMock, vmHost, SYSTEM_VM_ACCESS_DETAILS, SYSTEM_VM_ACCESS_DETAILS);

        Mockito.verify(caManagerMock, times(2)).issueCertificate(any(), any(), any(), any(), any());
        Mockito.verify(caManagerMock, times(2)).deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS);
    }

    @Test
    public void provisionSystemVmCertificateRetriesAfterException() throws Exception {
        Host vmHost = stubCertificateIssuing();
        when(caManagerMock.deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS))
                .thenThrow(new AgentUnavailableException("agent not ready", 1L)).thenReturn(true);

        virtualMachineManagerImpl.provisionSystemVmCertificate(vmInstanceMock, vmHost, SYSTEM_VM_ACCESS_DETAILS, SYSTEM_VM_ACCESS_DETAILS);

        Mockito.verify(caManagerMock, times(2)).deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS);
    }

    @Test
    public void provisionSystemVmCertificateRetriesAfterCertificateIssuingException() throws Exception {
        Host vmHost = mock(Host.class);

        when(caManagerMock.issueCertificate(any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Certificate issuing failed"))
                .thenReturn(certificateMock);

        when(caManagerMock.deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS))
                .thenReturn(true);

        virtualMachineManagerImpl.provisionSystemVmCertificate(
                vmInstanceMock, vmHost, SYSTEM_VM_ACCESS_DETAILS, SYSTEM_VM_ACCESS_DETAILS);

        Mockito.verify(caManagerMock, times(2)).issueCertificate(any(), any(), any(), any(), any());
        Mockito.verify(caManagerMock, times(1)).deployCertificate(
                vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS);
    }

    @Test
    public void provisionSystemVmCertificateFailsAfterThreeFailedDeployments() throws Exception {
        Host vmHost = stubCertificateIssuing();
        when(caManagerMock.deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS)).thenReturn(false);

        Assert.assertThrows(CloudRuntimeException.class, () ->
                virtualMachineManagerImpl.provisionSystemVmCertificate(vmInstanceMock, vmHost, SYSTEM_VM_ACCESS_DETAILS, SYSTEM_VM_ACCESS_DETAILS));

        Mockito.verify(caManagerMock, times(3)).deployCertificate(vmHost, certificateMock, false, SYSTEM_VM_ACCESS_DETAILS);
    }

    @Test
    public void recreateCheckpointsKvmOnVmAfterMigrationTestReturnIfNotKvm() {
        Mockito.doReturn(HypervisorType.VMware).when(vmInstanceMock).getHypervisorType();

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(volumeDaoMock, never()).findByInstance(Mockito.anyLong());
    }

    @Test
    public void recreateCheckpointsKvmOnVmAfterMigrationTestReturnIfVolumesDoNotHaveCheckpoints() throws OperationTimedoutException, AgentUnavailableException {
        Mockito.doReturn(HypervisorType.KVM).when(vmInstanceMock).getHypervisorType();
        Mockito.doReturn(new ArrayList<VolumeObjectTO>()).when(virtualMachineManagerImpl).getVmVolumesWithCheckpointsToRecreate(Mockito.any());

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(agentManagerMock, never()).send(Mockito.anyLong(), (Command) any());
    }

    @Test (expected = CloudRuntimeException.class)
    public void recreateCheckpointsKvmOnVmAfterMigrationTestAgentUnavailableThrowsCloudRuntimeExceptionAndEndsSnapshotChains() throws OperationTimedoutException, AgentUnavailableException {
        Mockito.doReturn(HypervisorType.KVM).when(vmInstanceMock).getHypervisorType();
        Mockito.doReturn(List.of(new VolumeObjectTO())).when(virtualMachineManagerImpl).getVmVolumesWithCheckpointsToRecreate(Mockito.any());

        doThrow(new AgentUnavailableException(0)).when(agentManagerMock).send(Mockito.anyLong(), (Command) any());
        Mockito.doNothing().when(snapshotManagerMock).endSnapshotChainForVolume(Mockito.anyLong(), Mockito.any());

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(snapshotManagerMock, Mockito.times(1)).endSnapshotChainForVolume(Mockito.anyLong(),any());
    }

    @Test (expected = CloudRuntimeException.class)
    public void recreateCheckpointsKvmOnVmAfterMigrationTestOperationTimedoutExceptionThrowsCloudRuntimeExceptionAndEndsSnapshotChains() throws OperationTimedoutException, AgentUnavailableException {
        Mockito.doReturn(HypervisorType.KVM).when(vmInstanceMock).getHypervisorType();
        Mockito.doReturn(List.of(new VolumeObjectTO())).when(virtualMachineManagerImpl).getVmVolumesWithCheckpointsToRecreate(Mockito.any());

        doThrow(new OperationTimedoutException(null, 0, 0, 0, false)).when(agentManagerMock).send(Mockito.anyLong(), (Command) any());
        Mockito.doNothing().when(snapshotManagerMock).endSnapshotChainForVolume(Mockito.anyLong(), Mockito.any());

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(snapshotManagerMock, Mockito.times(1)).endSnapshotChainForVolume(Mockito.anyLong(),any());
    }

    @Test
    public void recreateCheckpointsKvmOnVmAfterMigrationTestRecreationFails() throws OperationTimedoutException, AgentUnavailableException {
        Mockito.doReturn(HypervisorType.KVM).when(vmInstanceMock).getHypervisorType();
        Mockito.doReturn(List.of(new VolumeObjectTO())).when(virtualMachineManagerImpl).getVmVolumesWithCheckpointsToRecreate(Mockito.any());

        Mockito.doReturn(new com.cloud.agent.api.Answer(null, false, null)).when(agentManagerMock).send(Mockito.anyLong(), (Command) any());
        Mockito.doNothing().when(snapshotManagerMock).endSnapshotChainForVolume(Mockito.anyLong(), Mockito.any());

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(snapshotManagerMock, Mockito.times(1)).endSnapshotChainForVolume(Mockito.anyLong(),any());
    }

    @Test
    public void recreateCheckpointsKvmOnVmAfterMigrationTestRecreationSucceeds() throws OperationTimedoutException, AgentUnavailableException {
        Mockito.doReturn(HypervisorType.KVM).when(vmInstanceMock).getHypervisorType();
        Mockito.doReturn(List.of(new VolumeObjectTO())).when(virtualMachineManagerImpl).getVmVolumesWithCheckpointsToRecreate(Mockito.any());

        Mockito.doReturn(new com.cloud.agent.api.Answer(null, true, null)).when(agentManagerMock).send(Mockito.anyLong(), (Command) any());

        virtualMachineManagerImpl.recreateCheckpointsKvmOnVmAfterMigration(vmInstanceMock, 0);

        verify(snapshotManagerMock, never()).endSnapshotChainForVolume(Mockito.anyLong(),any());
    }

    @Test
    public void updateStartCommandWithExternalDetails_nonExternalHypervisor_noAction() {
        Host host = mock(Host.class);
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        StartCommand command = mock(StartCommand.class);

        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);

        virtualMachineManagerImpl.updateStartCommandWithExternalDetails(host, vmTO, command);

        verify(command, never()).setExternalDetails(any());
    }

    @Test
    public void updateStartCommandWithExternalDetails_externalHypervisor_setsExternalDetails() {
        Host host = mock(Host.class);
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        StartCommand command = mock(StartCommand.class);
        NicTO nic = mock(NicTO.class);

        when(host.getHypervisorType()).thenReturn(HypervisorType.External);
        when(vmTO.getExternalDetails()).thenReturn(new HashMap<>());
        when(vmTO.getNics()).thenReturn(new NicTO[]{nic});
        when(nic.isDefaultNic()).thenReturn(true);
        when(networkService.getNicVlanValueForExternalVm(nic)).thenReturn("segmentName");
        when(extensionsManager.getExternalAccessDetails(eq(host), any())).thenReturn(new HashMap<>());

        virtualMachineManagerImpl.updateStartCommandWithExternalDetails(host, vmTO, command);

        verify(command).setExternalDetails(any());
    }

    @Test
    public void updateStopCommandForExternalHypervisorType_nonExternalHypervisor_noAction() {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        StopCommand stopCommand = mock(StopCommand.class);

        virtualMachineManagerImpl.updateStopCommandForExternalHypervisorType(HypervisorType.KVM, vmProfile, stopCommand);

        verify(stopCommand, never()).setExternalDetails(any());
    }

    @Test
    public void updateStopCommandForExternalHypervisorType_externalHypervisor_setsExternalDetails() {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        StopCommand stopCommand = mock(StopCommand.class);
        HostVO host = mock(HostVO.class);
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        when(vmProfile.getHostId()).thenReturn(1L);
        when(hostDaoMock.findById(1L)).thenReturn(host);
        when(stopCommand.getVirtualMachine()).thenReturn(vmTO);
        when(vmTO.getExternalDetails()).thenReturn(new HashMap<>());
        when(extensionsManager.getExternalAccessDetails(eq(host), any())).thenReturn(new HashMap<>());
        doReturn(mock(VirtualMachineTO.class)).when(virtualMachineManagerImpl).toVmTO(any());
        virtualMachineManagerImpl.updateStopCommandForExternalHypervisorType(HypervisorType.External, vmProfile, stopCommand);
        verify(stopCommand).setExternalDetails(any());
    }

    @Test
    public void updateRebootCommandWithExternalDetails_nonExternalHypervisor_noAction() {
        Host host = mock(Host.class);
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        RebootCommand rebootCmd = mock(RebootCommand.class);
        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);
        virtualMachineManagerImpl.updateRebootCommandWithExternalDetails(host, vmTO, rebootCmd);
        verify(rebootCmd, never()).setExternalDetails(any());
    }

    @Test
    public void updateRebootCommandWithExternalDetails_externalHypervisor_setsExternalDetails() {
        Host host = mock(Host.class);
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        RebootCommand rebootCmd = mock(RebootCommand.class);
        when(host.getHypervisorType()).thenReturn(HypervisorType.External);
        when(vmTO.getExternalDetails()).thenReturn(new HashMap<>());
        when(extensionsManager.getExternalAccessDetails(eq(host), any())).thenReturn(new HashMap<>());
        virtualMachineManagerImpl.updateRebootCommandWithExternalDetails(host, vmTO, rebootCmd);
        verify(rebootCmd).setExternalDetails(any());
    }

    @Test
    public void updateExternalVmDetailsFromPrepareAnswer_nullDetails_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        UserVmVO userVmVO = mock(UserVmVO.class);
        virtualMachineManagerImpl.updateExternalVmDetailsFromPrepareAnswer(vmTO, userVmVO, null);
        verify(vmTO, never()).setDetails(any());
        verify(userVmVO, never()).setDetails(any());
        verify(userVmDaoMock, never()).saveDetails(any());
    }

    @Test
    public void updateExternalVmDetailsFromPrepareAnswer_sameDetails_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        UserVmVO userVmVO = mock(UserVmVO.class);
        Map<String, String> details = new HashMap<>();
        when(vmTO.getDetails()).thenReturn(details);
        virtualMachineManagerImpl.updateExternalVmDetailsFromPrepareAnswer(vmTO, userVmVO, details);
        verify(vmTO, never()).setDetails(any());
        verify(userVmVO, never()).setDetails(any());
        verify(userVmDaoMock, never()).saveDetails(any());
    }

    @Test
    public void updateExternalVmDataFromPrepareAnswer_vncPasswordUpdated_updatesPassword() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);
        UserVmVO userVmVO = mock(UserVmVO.class);
        when(updatedTO.getVncPassword()).thenReturn("newPassword");
        when(vmTO.getVncPassword()).thenReturn("oldPassword");
        when(userVmDaoMock.findById(anyLong())).thenReturn(userVmVO);
        virtualMachineManagerImpl.updateExternalVmDataFromPrepareAnswer(vmTO, updatedTO);
        verify(userVmVO).setVncPassword("newPassword");
        verify(vmTO).setVncPassword("newPassword");
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_nullNics_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);
        when(vmTO.getNics()).thenReturn(null);
        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);
        verify(_nicsDao, never()).findByUuid(anyString());
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_updatesNicsSuccessfully() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);
        NicTO nicTO = mock(NicTO.class);
        NicTO updatedNicTO = mock(NicTO.class);

        when(vmTO.getNics()).thenReturn(new NicTO[]{nicTO});
        when(updatedTO.getNics()).thenReturn(new NicTO[]{updatedNicTO});
        when(nicTO.getNicUuid()).thenReturn("nic-uuid");
        when(nicTO.getMac()).thenReturn("mac-a");
        when(updatedNicTO.getNicUuid()).thenReturn("nic-uuid");
        when(updatedNicTO.getMac()).thenReturn("mac-b");
        when(_nicsDao.findByUuid("nic-uuid")).thenReturn(mock(NicVO.class));

        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);

        verify(_nicsDao).findByUuid("nic-uuid");
        verify(_nicsDao).update(anyLong(), any(NicVO.class));
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_noMatchingNicUuid_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);
        NicTO nicTO = mock(NicTO.class);
        NicTO updatedNicTO = mock(NicTO.class);

        when(vmTO.getNics()).thenReturn(new NicTO[]{nicTO});
        when(updatedTO.getNics()).thenReturn(new NicTO[]{updatedNicTO});
        when(nicTO.getNicUuid()).thenReturn("nic-uuid");
        when(updatedNicTO.getNicUuid()).thenReturn("different-uuid");

        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);

        verify(_nicsDao, never()).findByUuid(anyString());
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_nullUpdatedNics_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);

        when(vmTO.getNics()).thenReturn(new NicTO[]{mock(NicTO.class)});
        when(updatedTO.getNics()).thenReturn(null);

        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);

        verify(_nicsDao, never()).findByUuid(anyString());
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_nullVmNics_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);

        when(vmTO.getNics()).thenReturn(null);
        when(updatedTO.getNics()).thenReturn(new NicTO[]{mock(NicTO.class)});

        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);

        verify(_nicsDao, never()).findByUuid(anyString());
    }

    @Test
    public void updateExternalVmNicsFromPrepareAnswer_emptyNics_noAction() {
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        VirtualMachineTO updatedTO = mock(VirtualMachineTO.class);

        when(vmTO.getNics()).thenReturn(new NicTO[]{});
        when(updatedTO.getNics()).thenReturn(new NicTO[]{});

        virtualMachineManagerImpl.updateExternalVmNicsFromPrepareAnswer(vmTO, updatedTO);

        verify(_nicsDao, never()).findByUuid(anyString());
    }

    @Test
    public void processPrepareExternalProvisioning_nonExternalHypervisor_noAction() throws OperationTimedoutException, AgentUnavailableException {
        Host host = mock(Host.class);
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        VirtualMachineTemplate template = mock(VirtualMachineTemplate.class);
        when(vmProfile.getTemplate()).thenReturn(template);
        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);
        virtualMachineManagerImpl.processPrepareExternalProvisioning(true, host, vmProfile, mock(DataCenter.class));
        verify(agentManagerMock, never()).send(anyLong(), any(Command.class));
    }

    @Test
    public void processPrepareExternalProvisioning_externalHypervisor_sendsCommand() throws OperationTimedoutException, AgentUnavailableException {
        Host host = mock(Host.class);
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        VirtualMachineTemplate template = mock(VirtualMachineTemplate.class);
        when(vmProfile.getTemplate()).thenReturn(template);
        NicTO[] nics = new NicTO[]{mock(NicTO.class)};
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        when(vmTO.getNics()).thenReturn(nics);
        doReturn(vmTO).when(virtualMachineManagerImpl).toVmTO(vmProfile);
        ExtensionDetailsVO detailsVO = mock(ExtensionDetailsVO.class);
        when(host.getHypervisorType()).thenReturn(HypervisorType.External);
        when(template.getExtensionId()).thenReturn(1L);
        when(extensionDetailsDao.findDetail(eq(1L), eq(ApiConstants.ORCHESTRATOR_REQUIRES_PREPARE_VM))).thenReturn(detailsVO);
        when(detailsVO.getValue()).thenReturn("true");
        PrepareExternalProvisioningAnswer answer = mock(PrepareExternalProvisioningAnswer.class);
        when(answer.getResult()).thenReturn(true);
        when(answer.getVirtualMachineTO()).thenReturn(vmTO);
        when(agentManagerMock.send(anyLong(), any(Command.class))).thenReturn(answer);
        virtualMachineManagerImpl.processPrepareExternalProvisioning(true, host, vmProfile, mock(DataCenter.class));
        verify(agentManagerMock).send(anyLong(), any(Command.class));
    }

    @Test
    public void testPrepVMSpecForUnmanageInstance() {
        // Arrange
        final Long accountId = 1L;
        final Long offeringId = 1L;
        final Long templateId = 1L;

        // Mock vm
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getId()).thenReturn(vmInstanceVoMockId);
        when(vm.getAccountId()).thenReturn(accountId);
        when(vm.getServiceOfferingId()).thenReturn(offeringId);
        when(vm.getTemplateId()).thenReturn(templateId);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceDaoMock.findById(vmInstanceVoMockId)).thenReturn(vm);

        // Mock owner
        AccountVO owner = Mockito.mock(AccountVO.class);
        when(_entityMgr.findById(Account.class, accountId)).thenReturn(owner);

        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        when(serviceOfferingDaoMock.findById(vmInstanceVoMockId, offeringId)).thenReturn(offering);

        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        when(_entityMgr.findByIdIncludingRemoved(VirtualMachineTemplate.class, templateId)).thenReturn(template);

        when(hostMock.getClusterId()).thenReturn(clusterMockId);

        // Mock cpuOvercommitRatio and ramOvercommitRatio
        ClusterDetailsVO cpuOvercommitRatio = Mockito.mock(ClusterDetailsVO.class);
        when(cpuOvercommitRatio.getValue()).thenReturn("1.0");
        when(_clusterDetailsDao.findDetail(clusterMockId, VmDetailConstants.CPU_OVER_COMMIT_RATIO)).thenReturn(cpuOvercommitRatio);
        ClusterDetailsVO ramOvercommitRatio = Mockito.mock(ClusterDetailsVO.class);
        when(ramOvercommitRatio.getValue()).thenReturn("1.0");
        when(_clusterDetailsDao.findDetail(clusterMockId, VmDetailConstants.MEMORY_OVER_COMMIT_RATIO)).thenReturn(ramOvercommitRatio);

        // Mock NICs
        List<NicVO> nics = new ArrayList<>();
        NicVO nic1 = Mockito.mock(NicVO.class);
        when(nic1.getDeviceId()).thenReturn(1);
        nics.add(nic1);
        NicVO nic2 = Mockito.mock(NicVO.class);
        when(nic2.getDeviceId()).thenReturn(0);
        nics.add(nic2);
        when(_nicsDao.listByVmId(vmInstanceVoMockId)).thenReturn(nics);

        Network networkMock = Mockito.mock(Network.class);
        when(networkModel.getNetwork(anyLong())).thenReturn(networkMock);

        when(volumeVoMock.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(volumeVoMock.getDeviceId()).thenReturn(0L);
        when(volumeVoMock.getPath()).thenReturn("/");
        when(volumeVoMock.getDiskOfferingId()).thenReturn(1L);
        when(volumeDaoMock.findUsableVolumesForInstance(vmInstanceVoMockId)).thenReturn(List.of(volumeVoMock));

        VolumeInfo volumeInfo = mock(VolumeInfo.class);
        DataTO dataTO = mock(DataTO.class);
        when(volumeInfo.getTO()).thenReturn(dataTO);
        when(volumeDataFactoryMock.getVolume(anyLong())).thenReturn(volumeInfo);
        when(storageManager.getDiskWithThrottling(any(), any(), anyLong(), anyString(), anyLong(), anyLong())).thenReturn(Mockito.mock(DiskTO.class));

        Map<String, String> details = new HashMap<>();
        details.put(VirtualMachineProfile.Param.BootType.getName(), "BIOS");
        details.put(VirtualMachineProfile.Param.BootMode.getName(), "LEGACY");
        details.put(VirtualMachineProfile.Param.UefiFlag.getName(), "Yes");
        when(vmInstanceDetailsDao.listDetailsKeyPairs(anyLong(), anyList())).thenReturn(details);

        com.cloud.hypervisor.HypervisorGuru guru = Mockito.mock(com.cloud.hypervisor.HypervisorGuru.class);
        when(_hvGuruMgr.getGuru(HypervisorType.KVM)).thenReturn(guru);
        VirtualMachineTO vmTO = new VirtualMachineTO() {};
        when(guru.implement(any(VirtualMachineProfile.class))).thenAnswer((Answer<VirtualMachineTO>) invocation -> {
            VirtualMachineProfile profile = invocation.getArgument(0);
            assertEquals("BIOS", profile.getParameter(VirtualMachineProfile.Param.BootType));
            return vmTO;
        });

        // Act
        VirtualMachineTO result = virtualMachineManagerImpl.prepVmSpecForUnmanageCmd(vmInstanceVoMockId, hostMockId);

        // Assert
        assertNotNull(result);
        assertEquals(vmTO, result);
        verify(_clusterDetailsDao, times(2)).findDetail(eq(clusterMockId), anyString());
        verify(vmInstanceDetailsDao).listDetailsKeyPairs(anyLong(), anyList());
    }

    @Test
    public void testPersistDomainForKvmForRunningVmSuccess() throws AgentUnavailableException, OperationTimedoutException {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        UnmanageInstanceAnswer successAnswer = new UnmanageInstanceAnswer(null, true, "success");
        when(agentManagerMock.send(anyLong(), any(Command.class))).thenReturn(successAnswer);
        virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null);
        ArgumentCaptor<Long> hostIdCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<UnmanageInstanceCommand> commandCaptor = ArgumentCaptor.forClass(UnmanageInstanceCommand.class);
        verify(agentManagerMock).send(hostIdCaptor.capture(), commandCaptor.capture());
        assertEquals(hostMockId, hostIdCaptor.getValue().longValue());
    }

    @Test
    public void testPersistDomainForKvmForStoppedVmSuccess() throws AgentUnavailableException, OperationTimedoutException {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Stopped);
        VirtualMachineTO vmTO = new VirtualMachineTO() {};
        vmTO.setName(vmName);
        doReturn(vmTO).when(virtualMachineManagerImpl).prepVmSpecForUnmanageCmd(vmInstanceVoMockId, 1L);
        UnmanageInstanceAnswer successAnswer = new UnmanageInstanceAnswer(null, true, "success");
        when(agentManagerMock.send(anyLong(), any(UnmanageInstanceCommand.class))).thenReturn(successAnswer);
        when(virtualMachineManagerImpl.findClusterAndHostIdForVm(vmInstanceMock, false)).thenReturn(new Pair<>(clusterMockId, hostMockId));
        virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null);
        ArgumentCaptor<Long> hostIdCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<UnmanageInstanceCommand> commandCaptor = ArgumentCaptor.forClass(UnmanageInstanceCommand.class);
        verify(agentManagerMock).send(hostIdCaptor.capture(), commandCaptor.capture());
        assertEquals(1L, hostIdCaptor.getValue().longValue());
        UnmanageInstanceCommand sentCommand = commandCaptor.getValue();
        assertNotNull(sentCommand.getVm());
        assertEquals(vmTO, sentCommand.getVm());
        assertEquals(vmName, sentCommand.getInstanceName());
        verify(virtualMachineManagerImpl).prepVmSpecForUnmanageCmd(vmInstanceVoMockId, 1L);
    }


    @Test
    public void testMigrateRejectsExplicitDestinationInPausedCluster() {
        Host destinationHost = mock(Host.class);
        DeployDestination destination = mock(DeployDestination.class);
        long destinationClusterId = clusterMockId + 1;
        when(hostDaoMock.findById(hostMockId)).thenReturn(hostMock);
        when(hostMock.getClusterId()).thenReturn(clusterMockId);
        when(destination.getHost()).thenReturn(destinationHost);
        when(destinationHost.getClusterId()).thenReturn(destinationClusterId);
        when(_dpMgr.isClusterPausedForNewVmPlacements(destinationClusterId)).thenReturn(true);

        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class,
                () -> virtualMachineManagerImpl.migrate(vmInstanceMock, hostMockId, destination));

        assertEquals("Cluster " + destinationClusterId + " is temporarily paused for new VM placements.", exception.getMessage());
    }

    @Test
    public void testMigrationWithinOneClusterDoesNotCheckPlacementPause() {
        Host destinationHost = mock(Host.class);
        when(hostMock.getClusterId()).thenReturn(clusterMockId);
        when(destinationHost.getClusterId()).thenReturn(clusterMockId);

        virtualMachineManagerImpl.checkIncomingMigrationPlacement(hostMock, destinationHost);

        verify(_dpMgr, never()).isClusterPausedForNewVmPlacements(clusterMockId);
    }

    @Test
    public void testPersistDomainForKvmForStoppedVmNoHost() {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Stopped);
        VirtualMachineTO vmTO = new VirtualMachineTO() {};
        vmTO.setName(vmName);
        when(virtualMachineManagerImpl.findClusterAndHostIdForVm(vmInstanceMock, false)).thenReturn(new Pair<>(clusterMockId, null));
        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null));
        assertEquals("vm.unmanage.kvm.no.host", exception.getMessageKey());
    }

    @Test
    public void testPersistDomainForKvmForRunningVmAgentFailure() throws AgentUnavailableException, OperationTimedoutException {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        UnmanageInstanceAnswer failureAnswer = new UnmanageInstanceAnswer(null, false, "failure");
        when(agentManagerMock.send(anyLong(), any(UnmanageInstanceCommand.class))).thenReturn(failureAnswer);
        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null));
        assertEquals("vm.unmanage.kvm.persist.failed", exception.getMessageKey());
    }

    @Test
    public void testPersistDomainForKvmAgentUnavailable() throws AgentUnavailableException, OperationTimedoutException {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        doThrow(new AgentUnavailableException("Agent down", hostMockId)).when(agentManagerMock).send(anyLong(), any(UnmanageInstanceCommand.class));
        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null));
        assertEquals("vm.unmanage.kvm.command.failed", exception.getMessageKey());
    }

    @Test(expected = ConcurrentOperationException.class)
    public void testUnmanagePendingHaWork() {
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId)).thenReturn(Collections.emptyList());
        when(_haMgr.hasPendingHaWork(vmInstanceVoMockId)).thenReturn(true);
        virtualMachineManagerImpl.unmanage(vmMockUuid, null);
    }

    @Test
    public void testPersistDomainForKvmOperationTimedOut() throws AgentUnavailableException, OperationTimedoutException {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        doThrow(new OperationTimedoutException(null, hostMockId, 123L, 60, false)).when(agentManagerMock).send(anyLong(), any(UnmanageInstanceCommand.class));
        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.persistDomainForKVM(vmInstanceMock, null));
        assertEquals("vm.unmanage.kvm.command.failed", exception.getMessageKey());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testUnmanageVmRemoved() {
        when(vmInstanceMock.getRemoved()).thenReturn(new Date());
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        virtualMachineManagerImpl.unmanage(vmMockUuid, null);
    }

    @Test(expected = ConcurrentOperationException.class)
    public void testUnmanagePendingWorkJobs() {
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        List<VmWorkJobVO> pendingJobs = new ArrayList<>();
        VmWorkJobVO vmWorkJobVO = mock(VmWorkJobVO.class);
        pendingJobs.add(vmWorkJobVO);
        when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId)).thenReturn(pendingJobs);
        virtualMachineManagerImpl.unmanage(vmMockUuid, null);
    }

    /**
     * A pending remove-nic job for a different nic on the same vm must not swallow the removal of
     * this nic: the pending-job lookup has to be keyed on the nic uuid so that a new job is
     * submitted for this nic instead of joining the other nic's job. Regression test for the
     * concurrent-removeNic collapse.
     */
    @Test
    public void removeNicFromVmThroughJobQueueDoesNotJoinAnotherNicsPendingJob() {
        String commandName = VmWorkRemoveNicFromVm.class.getName();
        String nicUuid = UUID.randomUUID().toString();

        Nic nic = mock(Nic.class);
        when(nic.getId()).thenReturn(42L);
        when(nic.getUuid()).thenReturn(nicUuid);

        // A pending remove-nic job exists for the vm (e.g. for another nic); the nic-agnostic
        // lookup would return it, but the nic-keyed lookup finds nothing for this nic. This stub is
        // lenient because the fixed code never consults the nic-agnostic 3-arg lookup - only the
        // buggy code does, where this job is what it wrongly joins.
        Mockito.lenient().when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId, commandName))
                .thenReturn(Collections.singletonList(mock(VmWorkJobVO.class)));
        when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId, commandName, nicUuid))
                .thenReturn(Collections.emptyList());

        VmWorkJobVO newJob = mock(VmWorkJobVO.class);
        when(newJob.getId()).thenReturn(100L);
        doReturn(new Pair<VmWorkJobVO, VmWork>(newJob, mock(VmWork.class)))
                .when(virtualMachineManagerImpl).createWorkJobAndWorkInfo(commandName, vmInstanceVoMockId);
        doNothing().when(virtualMachineManagerImpl).setCmdInfoAndSubmitAsyncJob(any(), any(), anyLong());

        AsyncJobExecutionContext execContext = mock(AsyncJobExecutionContext.class);
        try (MockedStatic<AsyncJobExecutionContext> ignored = Mockito.mockStatic(AsyncJobExecutionContext.class)) {
            when(AsyncJobExecutionContext.getCurrentExecutionContext()).thenReturn(execContext);

            virtualMachineManagerImpl.removeNicFromVmThroughJobQueue(vmInstanceMock, nic);

            // A new job must be created for this nic, stamped with the nic uuid, submitted and joined.
            verify(virtualMachineManagerImpl, times(1)).createWorkJobAndWorkInfo(commandName, vmInstanceVoMockId);
            verify(newJob, times(1)).setSecondaryObjectIdentifier(nicUuid);
            verify(virtualMachineManagerImpl, times(1)).setCmdInfoAndSubmitAsyncJob(eq(newJob), any(), eq(vmInstanceVoMockId));
            verify(execContext, times(1)).joinJob(100L);
        }
    }

    /**
     * When a pending remove-nic job already exists for this same nic, the request must join it
     * rather than submit a duplicate: per-nic deduplication still holds.
     */
    @Test
    public void removeNicFromVmThroughJobQueueJoinsExistingJobForSameNic() {
        String commandName = VmWorkRemoveNicFromVm.class.getName();
        String nicUuid = UUID.randomUUID().toString();

        Nic nic = mock(Nic.class);
        when(nic.getUuid()).thenReturn(nicUuid);

        VmWorkJobVO existingJob = mock(VmWorkJobVO.class);
        when(existingJob.getId()).thenReturn(77L);
        when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId, commandName, nicUuid))
                .thenReturn(Collections.singletonList(existingJob));

        AsyncJobExecutionContext execContext = mock(AsyncJobExecutionContext.class);
        try (MockedStatic<AsyncJobExecutionContext> ignored = Mockito.mockStatic(AsyncJobExecutionContext.class)) {
            when(AsyncJobExecutionContext.getCurrentExecutionContext()).thenReturn(execContext);

            virtualMachineManagerImpl.removeNicFromVmThroughJobQueue(vmInstanceMock, nic);

            verify(virtualMachineManagerImpl, never()).createWorkJobAndWorkInfo(anyString(), anyLong());
            verify(virtualMachineManagerImpl, never()).setCmdInfoAndSubmitAsyncJob(any(), any(), anyLong());
            verify(execContext, times(1)).joinJob(77L);
        }
    }

    /**
     * More than one pending remove-nic job for the same nic is an inconsistent state and must fail
     * fast rather than pick one arbitrarily. Mirrors the guard in addVmToNetworkThroughJobQueue.
     */
    @Test(expected = CloudRuntimeException.class)
    public void removeNicFromVmThroughJobQueueThrowsWhenMultiplePendingJobsForSameNic() {
        String commandName = VmWorkRemoveNicFromVm.class.getName();
        String nicUuid = UUID.randomUUID().toString();

        Nic nic = mock(Nic.class);
        when(nic.getUuid()).thenReturn(nicUuid);

        when(_workJobDao.listPendingWorkJobs(VirtualMachine.Type.Instance, vmInstanceVoMockId, commandName, nicUuid))
                .thenReturn(Arrays.asList(mock(VmWorkJobVO.class), mock(VmWorkJobVO.class)));

        virtualMachineManagerImpl.removeNicFromVmThroughJobQueue(vmInstanceMock, nic);
    }

    @Test
    public void testUnmanageHostNotFoundAfterTransaction() {
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        when(_workJobDao.listPendingWorkJobs(any(), anyLong())).thenReturn(Collections.emptyList());
        when(_haMgr.hasPendingHaWork(anyLong())).thenReturn(false);
        doReturn(guru).when(virtualMachineManagerImpl).getVmGuru(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMSnapshots(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMNics(any(VirtualMachineProfile.class), any(VMInstanceVO.class));
        doNothing().when(virtualMachineManagerImpl).unmanageVMVolumes(vmInstanceMock);
        doNothing().when(guru).finalizeUnmanage(vmInstanceMock);
        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class)) {
            when(ApiDBUtils.findHostById(hostMockId)).thenReturn(null);
            Pair<Boolean, String> result = virtualMachineManagerImpl.unmanage(vmMockUuid, null);
            assertNull(result.second());
        }
    }

    @Test
    public void testUnmanageSuccessNonKvm() {
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        when(hostMock.getUuid()).thenReturn(hostUuid);
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        when(_workJobDao.listPendingWorkJobs(any(), anyLong())).thenReturn(Collections.emptyList());
        when(_haMgr.hasPendingHaWork(anyLong())).thenReturn(false);
        doReturn(guru).when(virtualMachineManagerImpl).getVmGuru(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMSnapshots(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMNics(any(VirtualMachineProfile.class), any(VMInstanceVO.class));
        doNothing().when(virtualMachineManagerImpl).unmanageVMVolumes(vmInstanceMock);
        doNothing().when(guru).finalizeUnmanage(vmInstanceMock);
        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class)) {
            when(ApiDBUtils.findHostById(hostMockId)).thenReturn(hostMock);
            try (MockedStatic<ActionEventUtils> actionUtil = Mockito.mockStatic(ActionEventUtils.class)) {
                actionUtil.when(() -> ActionEventUtils.onActionEvent(
                        anyLong(), anyLong(), anyLong(),
                        anyString(), anyString(),
                        anyLong(), anyString()
                )).thenReturn(1L);

                Pair<Boolean, String> result = virtualMachineManagerImpl.unmanage(vmMockUuid, null);
                assertNotNull(result);
                assertTrue(result.first());
                assertEquals(hostUuid, result.second());

                verify(virtualMachineManagerImpl, never()).persistDomainForKVM(any(VMInstanceVO.class), anyLong());
                verify(virtualMachineManagerImpl, times(1)).unmanageVMSnapshots(vmInstanceMock);
                verify(virtualMachineManagerImpl, times(1)).unmanageVMNics(any(VirtualMachineProfile.class), any(VMInstanceVO.class));
                verify(virtualMachineManagerImpl, times(1)).unmanageVMVolumes(vmInstanceMock);
                verify(guru, times(1)).finalizeUnmanage(vmInstanceMock);
            }
        }
    }

    @Test
    public void testUnmanageSuccessKvm() throws Exception {
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        when(hostMock.getUuid()).thenReturn(hostUuid);
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceDaoMock.findByUuid(vmMockUuid)).thenReturn(vmInstanceMock);
        when(_workJobDao.listPendingWorkJobs(any(), anyLong())).thenReturn(Collections.emptyList());
        when(_haMgr.hasPendingHaWork(anyLong())).thenReturn(false);
        doReturn(guru).when(virtualMachineManagerImpl).getVmGuru(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMSnapshots(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).unmanageVMNics(any(VirtualMachineProfile.class), any(VMInstanceVO.class));
        doNothing().when(virtualMachineManagerImpl).unmanageVMVolumes(vmInstanceMock);
        doNothing().when(guru).finalizeUnmanage(vmInstanceMock);
        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class)) {
            when(ApiDBUtils.findHostById(hostMockId)).thenReturn(hostMock);
            try (MockedStatic<ActionEventUtils> actionUtil = Mockito.mockStatic(ActionEventUtils.class)) {
                actionUtil.when(() -> ActionEventUtils.onActionEvent(
                        anyLong(), anyLong(), anyLong(),
                        anyString(), anyString(),
                        anyLong(), anyString()
                )).thenReturn(1L);
                UnmanageInstanceAnswer successAnswer = new UnmanageInstanceAnswer(null, true, "success");
                when(agentManagerMock.send(anyLong(), any(UnmanageInstanceCommand.class))).thenReturn(successAnswer);
                Pair<Boolean, String> result = virtualMachineManagerImpl.unmanage(vmMockUuid, null);
                assertNotNull(result);
                assertTrue(result.first());
                assertEquals(hostUuid, result.second());
                verify(virtualMachineManagerImpl, times(1)).persistDomainForKVM(vmInstanceMock, null);
                verify(virtualMachineManagerImpl, times(1)).unmanageVMSnapshots(vmInstanceMock);
                verify(virtualMachineManagerImpl, times(1)).unmanageVMNics(any(VirtualMachineProfile.class), any(VMInstanceVO.class));
                verify(virtualMachineManagerImpl, times(1)).unmanageVMVolumes(vmInstanceMock);
                verify(guru, times(1)).finalizeUnmanage(vmInstanceMock);
            }
        }
    }


    private NicVO mockNicInState(Nic.State state) {
        NicVO nic = mock(NicVO.class);
        when(nic.getState()).thenReturn(state);
        return nic;
    }

    private void mockVmForNicReconciliation(VirtualMachine.Type type, State state, Nic.State... nicStates) {
        when(vmInstanceDaoMock.findById(vmInstanceVoMockId)).thenReturn(vmInstanceMock);
        Mockito.lenient().when(vmInstanceMock.getType()).thenReturn(type);
        Mockito.lenient().when(vmInstanceMock.getState()).thenReturn(state);
        Mockito.lenient().when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        Mockito.lenient().when(vmInstanceMock.getDataCenterId()).thenReturn(zoneMockId);
        List<NicVO> nics = new ArrayList<>();
        for (Nic.State nicState : nicStates) {
            nics.add(mockNicInState(nicState));
        }
        Mockito.lenient().when(_nicsDao.listByVmId(vmInstanceVoMockId)).thenReturn(nics);
    }

    @Test
    public void reconcileNicsForRunningVmReReservesReleasedNicsOnTheVmHost() {
        mockVmForNicReconciliation(VirtualMachine.Type.User, State.Running, Nic.State.Reserved, Nic.State.Allocated);

        ReflectionTestUtils.invokeMethod(virtualMachineManagerImpl, "reconcileNicsForRunningVm", vmInstanceMock);

        ArgumentCaptor<VirtualMachineProfile> profileCaptor = ArgumentCaptor.forClass(VirtualMachineProfile.class);
        ArgumentCaptor<DeployDestination> destCaptor = ArgumentCaptor.forClass(DeployDestination.class);
        verify(networkOrchestrationServiceMock).reconcileNicsForRunningVm(profileCaptor.capture(), destCaptor.capture(), any());
        assertEquals(vmInstanceMock, profileCaptor.getValue().getVirtualMachine());
        assertEquals(hostMock, destCaptor.getValue().getHost());
    }

    @Test
    public void reconcileNicsForRunningVmSkipsVmWithoutReleasedNics() {
        mockVmForNicReconciliation(VirtualMachine.Type.User, State.Running, Nic.State.Reserved);

        ReflectionTestUtils.invokeMethod(virtualMachineManagerImpl, "reconcileNicsForRunningVm", vmInstanceMock);

        verify(networkOrchestrationServiceMock, never()).reconcileNicsForRunningVm(any(), any(), any());
    }

    @Test
    public void reconcileNicsForRunningVmSkipsSystemVms() {
        mockVmForNicReconciliation(VirtualMachine.Type.DomainRouter, State.Running, Nic.State.Allocated);

        ReflectionTestUtils.invokeMethod(virtualMachineManagerImpl, "reconcileNicsForRunningVm", vmInstanceMock);

        verify(networkOrchestrationServiceMock, never()).reconcileNicsForRunningVm(any(), any(), any());
    }

    @Test
    public void reconcileNicsForRunningVmSkipsVmThatDidNotReachRunning() {
        mockVmForNicReconciliation(VirtualMachine.Type.User, State.Stopped, Nic.State.Allocated);

        ReflectionTestUtils.invokeMethod(virtualMachineManagerImpl, "reconcileNicsForRunningVm", vmInstanceMock);

        verify(networkOrchestrationServiceMock, never()).reconcileNicsForRunningVm(any(), any(), any());
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithClvmVolumes() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;
        long poolId = 10L;

        VolumeVO clvmVolume1 = mock(VolumeVO.class);
        VolumeVO clvmVolume2 = mock(VolumeVO.class);

        when(clvmVolume1.getId()).thenReturn(1L);
        when(clvmVolume1.getPoolId()).thenReturn(poolId);
        when(clvmVolume2.getId()).thenReturn(2L);
        when(clvmVolume2.getPoolId()).thenReturn(poolId);

        StoragePoolVO clvmPool = mock(StoragePoolVO.class);
        when(clvmPool.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(clvmVolume1, clvmVolume2));
        when(storagePoolDaoMock.findById(poolId)).thenReturn(clvmPool);

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(1L, destHostId);
        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(2L, destHostId);
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithNonClvmVolumes() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;
        long poolId = 10L;

        VolumeVO nfsVolume = mock(VolumeVO.class);
        when(nfsVolume.getPoolId()).thenReturn(poolId);

        StoragePoolVO nfsPool = mock(StoragePoolVO.class);
        when(nfsPool.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(nfsVolume));
        when(storagePoolDaoMock.findById(poolId)).thenReturn(nfsPool);

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, never()).setClvmLockHostId(anyLong(), anyLong());
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithMixedVolumes() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;
        long clvmPoolId = 10L;
        long nfsPoolId = 20L;

        VolumeVO clvmVolume = mock(VolumeVO.class);
        VolumeVO nfsVolume = mock(VolumeVO.class);

        when(clvmVolume.getId()).thenReturn(1L);
        when(clvmVolume.getPoolId()).thenReturn(clvmPoolId);
        when(nfsVolume.getPoolId()).thenReturn(nfsPoolId);

        StoragePoolVO clvmPool = mock(StoragePoolVO.class);
        when(clvmPool.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM);

        StoragePoolVO nfsPool = mock(StoragePoolVO.class);
        when(nfsPool.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(clvmVolume, nfsVolume));
        when(storagePoolDaoMock.findById(clvmPoolId)).thenReturn(clvmPool);
        when(storagePoolDaoMock.findById(nfsPoolId)).thenReturn(nfsPool);

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(1L, destHostId);
        verify(clvmPoolManagerMock, never()).setClvmLockHostId(2L, destHostId);
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithNoVolumes() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Collections.emptyList());

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, never()).setClvmLockHostId(anyLong(), anyLong());
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithNullPoolId() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;

        VolumeVO volumeWithoutPool = mock(VolumeVO.class);
        when(volumeWithoutPool.getPoolId()).thenReturn(null);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(volumeWithoutPool));

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(storagePoolDaoMock, never()).findById(anyLong());
        verify(clvmPoolManagerMock, never()).setClvmLockHostId(anyLong(), anyLong());
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_WithNullPool() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;
        long poolId = 10L;

        VolumeVO volume = mock(VolumeVO.class);
        when(volume.getPoolId()).thenReturn(poolId);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(volume));
        when(storagePoolDaoMock.findById(poolId)).thenReturn(null);

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, never()).setClvmLockHostId(anyLong(), anyLong());
    }

    @Test
    public void testUpdateClvmLockHostForVmVolumes_MultipleClvmPools() throws Exception {
        long vmId = 100L;
        long destHostId = 2L;
        long pool1Id = 10L;
        long pool2Id = 20L;

        VolumeVO volume1 = mock(VolumeVO.class);
        VolumeVO volume2 = mock(VolumeVO.class);
        VolumeVO volume3 = mock(VolumeVO.class);

        when(volume1.getId()).thenReturn(1L);
        when(volume1.getPoolId()).thenReturn(pool1Id);
        when(volume2.getId()).thenReturn(2L);
        when(volume2.getPoolId()).thenReturn(pool2Id);
        when(volume3.getId()).thenReturn(3L);
        when(volume3.getPoolId()).thenReturn(pool1Id);

        StoragePoolVO clvmPool1 = mock(StoragePoolVO.class);
        when(clvmPool1.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM);

        StoragePoolVO clvmPool2 = mock(StoragePoolVO.class);
        when(clvmPool2.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM);

        when(volumeDaoMock.findByInstance(vmId)).thenReturn(Arrays.asList(volume1, volume2, volume3));
        when(storagePoolDaoMock.findById(pool1Id)).thenReturn(clvmPool1);
        when(storagePoolDaoMock.findById(pool2Id)).thenReturn(clvmPool2);

        ClvmPoolManager clvmPoolManagerMock = injectMockedClvmPoolManager();

        Method method = getUpdateClvmLockHostForVmVolumesMethod();
        method.invoke(virtualMachineManagerImpl, vmId, destHostId);

        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(1L, destHostId);
        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(2L, destHostId);
        verify(clvmPoolManagerMock, times(1)).setClvmLockHostId(3L, destHostId);
    }

    @Test
    public void cleanupAllocatedResourcesRemovesVolumesAndNics() {
        when(vmInstanceMock.getId()).thenReturn(1L);

        virtualMachineManagerImpl.cleanupAllocatedResources(vmInstanceMock);

        verify(volumeOrchestrationServiceMock).cleanupVolumes(1L);
        verify(networkOrchestrationServiceMock).cleanupNics(Mockito.argThat(profile -> profile.getVirtualMachine() == vmInstanceMock));
    }

    @Test
    public void testEnsureInstanceIsStoppedOnLastKnownHost_skipsExternal() throws Exception {
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.External);
        virtualMachineManagerImpl.ensureInstanceIsStoppedOnLastKnownHost(vmInstanceMock);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    @Test
    public void testEnsureInstanceIsStoppedOnLastKnownHost_noHostIdDoesNothing() throws Exception {
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceMock.getHostId()).thenReturn(null);
        when(vmInstanceMock.getLastHostId()).thenReturn(null);
        virtualMachineManagerImpl.ensureInstanceIsStoppedOnLastKnownHost(vmInstanceMock);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    @Test
    public void testEnsureInstanceIsStoppedOnLastKnownHost_fallsBackToLastHostId() throws Exception {
        StopCommand stopCommand = mock(StopCommand.class);
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceMock.getHostId()).thenReturn(null);
        when(vmInstanceMock.getLastHostId()).thenReturn(7L);
        doReturn(stopCommand).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        com.cloud.agent.api.Answer answer = mock(com.cloud.agent.api.Answer.class);
        when(answer.getResult()).thenReturn(true);
        when(agentManagerMock.send(eq(7L), any(StopCommand.class))).thenReturn(answer);

        virtualMachineManagerImpl.ensureInstanceIsStoppedOnLastKnownHost(vmInstanceMock);

        verify(agentManagerMock, times(1)).send(eq(7L), any(StopCommand.class));
    }

    @Test
    public void testEnsureInstanceIsStoppedOnLastKnownHost_agentUnavailableIsSwallowed() throws Exception {
        StopCommand stopCommand = mock(StopCommand.class);
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceMock.getHostId()).thenReturn(7L);
        doReturn(stopCommand).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        when(agentManagerMock.send(anyLong(), any(StopCommand.class)))
                .thenThrow(new AgentUnavailableException("down", 7L));

        // must not propagate, expunge continues
        virtualMachineManagerImpl.ensureInstanceIsStoppedOnLastKnownHost(vmInstanceMock);

        verify(agentManagerMock, times(1)).send(anyLong(), any(StopCommand.class));
    }

    /**
     * A missing report is weak evidence, so the stop must not be forced: sendStop() answers success for an
     * unreachable host when forced, which would free the addresses of an instance that is still running.
     */
    @Test
    public void testHandlePowerOffReport_missingReportUsesUnforcedStopAndKeepsResources() {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Migrating);
        when(vmInstanceMock.getPowerState()).thenReturn(VirtualMachine.PowerState.PowerReportMissing);
        doReturn(mock(VirtualMachineGuru.class)).when(virtualMachineManagerImpl).getVmGuru(any());
        doReturn(new Pair<>(false, "host did not answer")).when(virtualMachineManagerImpl)
                .sendStop(any(), any(), eq(false), eq(true));

        virtualMachineManagerImpl.handlePowerOffReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).sendStop(any(), any(), eq(false), eq(true));
        verify(virtualMachineManagerImpl, never()).releaseVmResources(any(), anyBoolean());
    }

    /**
     * A PowerOff report is the host stating the instance is down, so that path keeps its forced stop.
     */
    @Test
    public void testHandlePowerOffReport_powerOffKeepsForcedStop() {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Migrating);
        when(vmInstanceMock.getPowerState()).thenReturn(VirtualMachine.PowerState.PowerOff);
        doReturn(mock(VirtualMachineGuru.class)).when(virtualMachineManagerImpl).getVmGuru(any());
        doReturn(new Pair<>(false, "host did not answer")).when(virtualMachineManagerImpl)
                .sendStop(any(), any(), eq(true), eq(true));

        virtualMachineManagerImpl.handlePowerOffReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).sendStop(any(), any(), eq(true), eq(true));
        verify(virtualMachineManagerImpl, never()).releaseVmResources(any(), anyBoolean());
    }

    private void withDestroyForcestop(final boolean value, final ThrowingRunnable body) throws Throwable {
        final String previous = VirtualMachineManagerImpl.VmDestroyForcestop.defaultValue();
        try {
            overrideDefaultConfigValue(VirtualMachineManagerImpl.VmDestroyForcestop, String.valueOf(value));
            body.run();
        } finally {
            overrideDefaultConfigValue(VirtualMachineManagerImpl.VmDestroyForcestop, previous);
        }
    }

    @Test
    public void isHostGoneForNoHostOrMissingRecord() {
        assertTrue(virtualMachineManagerImpl.isHostGone(null));
        when(hostDaoMock.findById(hostMockId)).thenReturn(null);
        assertTrue(virtualMachineManagerImpl.isHostGone(hostMockId));
    }

    @Test
    public void isHostGoneOnlyForDownOrRemoved() {
        for (Status status : Status.values()) {
            when(hostMock.getStatus()).thenReturn(status);
            assertEquals(status.toString(), status == Status.Down || status == Status.Removed,
                    virtualMachineManagerImpl.isHostGone(hostMockId));
        }
    }

    @Test
    public void mayReleaseWithoutHostConfirmationNeverForAnUnforcedStop() {
        assertFalse(virtualMachineManagerImpl.mayReleaseWithoutHostConfirmation(vmInstanceMock, false, false));
        assertFalse(virtualMachineManagerImpl.mayReleaseWithoutHostConfirmation(vmInstanceMock, false, true));
        verify(hostDaoMock, never()).findById(anyLong());
    }

    @Test
    public void mayReleaseWithoutHostConfirmationForAnExplicitForcedStopWhateverTheHost() {
        assertTrue(virtualMachineManagerImpl.mayReleaseWithoutHostConfirmation(vmInstanceMock, true, false));
        verify(hostDaoMock, never()).findById(anyLong());
    }

    @Test
    public void mayReleaseWithoutHostConfirmationForADestroyOnlyWhenTheHostIsGone() {
        when(vmInstanceMock.getHostId()).thenReturn(hostMockId);
        for (Status status : new Status[] {Status.Up, Status.Connecting, Status.Disconnected, Status.Alert, Status.Rebalancing}) {
            when(hostMock.getStatus()).thenReturn(status);
            assertFalse(status.toString(), virtualMachineManagerImpl.mayReleaseWithoutHostConfirmation(vmInstanceMock, true, true));
        }
        for (Status status : new Status[] {Status.Down, Status.Removed}) {
            when(hostMock.getStatus()).thenReturn(status);
            assertTrue(status.toString(), virtualMachineManagerImpl.mayReleaseWithoutHostConfirmation(vmInstanceMock, true, true));
        }
    }

    @Test
    public void advanceStopForDestroyForcesOnlyWhenConfiguredAndThenOnlyIfTheHostIsGone() throws Throwable {
        doNothing().when(virtualMachineManagerImpl).advanceStop(anyString(), anyBoolean(), anyBoolean());
        withDestroyForcestop(true, () -> virtualMachineManagerImpl.advanceStopForDestroy("vm-uuid"));
        verify(virtualMachineManagerImpl).advanceStop("vm-uuid", true, true);
        withDestroyForcestop(false, () -> virtualMachineManagerImpl.advanceStopForDestroy("vm-uuid"));
        verify(virtualMachineManagerImpl).advanceStop("vm-uuid", false, false);
    }

    @Test
    public void explicitAdvanceStopDoesNotRequireTheHostToBeGone() throws Exception {
        doNothing().when(virtualMachineManagerImpl).advanceStop(anyString(), anyBoolean(), anyBoolean());
        virtualMachineManagerImpl.advanceStop("vm-uuid", true);
        verify(virtualMachineManagerImpl).advanceStop("vm-uuid", true, false);
    }

    @Test
    public void destroyStopsThroughTheDestroyStop() throws Exception {
        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstanceMock);
        when(vmInstanceMock.getState()).thenReturn(State.Running);
        doThrow(new CloudRuntimeException("host may still be running it")).when(virtualMachineManagerImpl).advanceStopForDestroy("vm-uuid");

        assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.destroy("vm-uuid", true));

        verify(virtualMachineManagerImpl).advanceStopForDestroy("vm-uuid");
        verify(virtualMachineManagerImpl, never()).advanceStop(anyString(), anyBoolean());
    }

    @Test
    public void advanceExpungeStopsThroughTheDestroyStop() throws Exception {
        when(vmInstanceMock.getUuid()).thenReturn("vm-uuid");
        when(vmInstanceMock.getRemoved()).thenReturn(null);
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        doThrow(new CloudRuntimeException("host may still be running it")).when(virtualMachineManagerImpl).advanceStopForDestroy("vm-uuid");

        assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceExpunge(vmInstanceMock));

        verify(virtualMachineManagerImpl).advanceStopForDestroy("vm-uuid");
        verify(virtualMachineManagerImpl, never()).advanceStop(anyString(), anyBoolean());
    }

    /**
     * A Running instance on a host whose StopCommand cannot be delivered. State changes are applied to the instance
     * so advanceStop() sees Stopping after StopRequested, as it would with the real state machine.
     */
    private VMInstanceVO runningVmWhoseStopCannotBeDelivered(final Status hostStatus) throws Exception {
        VMInstanceVO vm = new VMInstanceVO();
        ReflectionTestUtils.setField(vm, "id", 1L);
        ReflectionTestUtils.setField(vm, "uuid", "vm-uuid");
        ReflectionTestUtils.setField(vm, "instanceName", "i-2-1-VM");
        ReflectionTestUtils.setField(vm, "hostId", hostMockId);
        ReflectionTestUtils.setField(vm, "type", VirtualMachine.Type.User);
        ReflectionTestUtils.setField(vm, "hypervisorType", HypervisorType.KVM);
        ReflectionTestUtils.setField(vm, "state", State.Running);
        when(hostMock.getStatus()).thenReturn(hostStatus);
        doReturn(guru).when(virtualMachineManagerImpl).getVmGuru(vm);
        Mockito.doAnswer(invocation -> {
            VirtualMachine.Event event = invocation.getArgument(1);
            ReflectionTestUtils.setField(vm, "state", event == VirtualMachine.Event.StopRequested ? State.Stopping : State.Running);
            return true;
        }).when(virtualMachineManagerImpl).stateTransitTo(eq(vm), any(VirtualMachine.Event.class), any());
        when(agentManagerMock.send(anyLong(), any(StopCommand.class))).thenThrow(new AgentUnavailableException("Disconnected", hostMockId));
        return vm;
    }

    @Test
    public void destroyStopDoesNotReleaseWhenTheHostMayStillBeRunningTheInstance() throws Exception {
        VMInstanceVO vm = runningVmWhoseStopCannotBeDelivered(Status.Disconnected);

        assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        verify(virtualMachineManagerImpl, never()).releaseVmResources(any(), anyBoolean());
        verify(virtualMachineManagerImpl).stateTransitTo(vm, VirtualMachine.Event.OperationFailed, hostMockId);
        assertEquals(State.Running, vm.getState());
    }

    @Test
    public void destroyStopReleasesWhenTheHostIsDown() throws Exception {
        VMInstanceVO vm = runningVmWhoseStopCannotBeDelivered(Status.Down);
        doThrow(new CloudRuntimeException("released")).when(virtualMachineManagerImpl).releaseVmResources(any(), eq(true));

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        assertEquals("released", e.getMessage());
    }

    @Test
    public void explicitForcedStopStillReleasesWhenTheHostIsDisconnected() throws Exception {
        VMInstanceVO vm = runningVmWhoseStopCannotBeDelivered(Status.Disconnected);
        doThrow(new CloudRuntimeException("released")).when(virtualMachineManagerImpl).releaseVmResources(any(), eq(true));

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, false));

        assertEquals("released", e.getMessage());
    }

    /**
     * An instance in Starting cannot take StopRequested, so advanceStop() goes through the forced cleanup, which
     * releases the resources whatever the host answers.
     */
    private VMInstanceVO startingVmOnHost(final Status hostStatus) throws Exception {
        VMInstanceVO vm = new VMInstanceVO();
        ReflectionTestUtils.setField(vm, "id", 1L);
        ReflectionTestUtils.setField(vm, "uuid", "vm-uuid");
        ReflectionTestUtils.setField(vm, "instanceName", "i-2-1-VM");
        ReflectionTestUtils.setField(vm, "hostId", hostMockId);
        ReflectionTestUtils.setField(vm, "type", VirtualMachine.Type.User);
        ReflectionTestUtils.setField(vm, "hypervisorType", HypervisorType.KVM);
        ReflectionTestUtils.setField(vm, "state", State.Starting);
        when(hostMock.getStatus()).thenReturn(hostStatus);
        doReturn(guru).when(virtualMachineManagerImpl).getVmGuru(vm);
        doThrow(new NoTransitionException("no StopRequested from Starting")).when(virtualMachineManagerImpl)
                .stateTransitTo(vm, VirtualMachine.Event.StopRequested, hostMockId);
        doThrow(new CloudRuntimeException("cleaned up")).when(virtualMachineManagerImpl)
                .cleanup(any(), any(), any(), any(), eq(true));
        return vm;
    }

    @Test
    public void destroyStopOfAStalledInstanceFailsWhenTheHostDoesNotConfirm() throws Exception {
        VMInstanceVO vm = startingVmOnHost(Status.Disconnected);
        doReturn(new Pair<>(false, "host did not answer")).when(virtualMachineManagerImpl).sendStop(any(), any(), eq(false), eq(false));

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        assertTrue(e.getMessage().contains("host did not answer"));
        verify(virtualMachineManagerImpl, never()).cleanup(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    public void destroyStopOfAStalledInstanceCleansUpOnceAnUpHostConfirms() throws Exception {
        VMInstanceVO vm = startingVmOnHost(Status.Up);
        doReturn(new Pair<>(true, null)).when(virtualMachineManagerImpl).sendStop(any(), any(), eq(false), eq(false));

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        assertEquals("cleaned up", e.getMessage());
    }

    @Test
    public void destroyStopOfAStalledInstanceCleansUpWithoutAskingAHostThatIsDown() throws Exception {
        VMInstanceVO vm = startingVmOnHost(Status.Down);

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        assertEquals("cleaned up", e.getMessage());
        verify(virtualMachineManagerImpl, never()).sendStop(any(), any(), anyBoolean(), anyBoolean());
    }

    /**
     * An instance stuck in Migrating: hostId is the destination, lastHostId the source. StopRequested is not a
     * transition from Migrating, so advanceStop() goes through the forced cleanup.
     */
    private VMInstanceVO migratingVm(final Status destinationStatus, final Status sourceStatus) throws Exception {
        final long sourceHostId = hostMockId + 1;
        final HostVO sourceHost = mock(HostVO.class);
        when(sourceHost.getStatus()).thenReturn(sourceStatus);
        when(hostDaoMock.findById(sourceHostId)).thenReturn(sourceHost);
        VMInstanceVO vm = startingVmOnHost(destinationStatus);
        ReflectionTestUtils.setField(vm, "state", State.Migrating);
        ReflectionTestUtils.setField(vm, "lastHostId", sourceHostId);
        return vm;
    }

    @Test
    public void destroyStopOfAMigratingInstanceFailsWhileTheSourceHostMayStillRunIt() throws Exception {
        for (Status source : new Status[] {Status.Up, Status.Disconnected, Status.Alert}) {
            VMInstanceVO vm = migratingVm(Status.Down, source);

            CloudRuntimeException e = assertThrows(source.toString(), CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

            assertTrue(e.getMessage().contains("migrating from"));
        }
        verify(virtualMachineManagerImpl, never()).sendStop(any(), any(), anyBoolean(), anyBoolean());
        verify(virtualMachineManagerImpl, never()).cleanup(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    public void destroyStopOfAMigratingInstanceCleansUpWhenBothHostsAreGone() throws Exception {
        VMInstanceVO vm = migratingVm(Status.Down, Status.Removed);

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, true));

        assertEquals("cleaned up", e.getMessage());
    }

    @Test
    public void explicitForcedStopOfAMigratingInstanceIgnoresTheSourceHost() throws Exception {
        VMInstanceVO vm = migratingVm(Status.Down, Status.Up);

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop(vm, true, false));

        assertEquals("cleaned up", e.getMessage());
    }

    @Test
    public void migrationSourceIsOnlyConsideredForAMigratingInstance() throws Exception {
        VMInstanceVO vm = migratingVm(Status.Up, Status.Up);
        assertEquals(Long.valueOf(hostMockId + 1), virtualMachineManagerImpl.migrationSourceThatMayBeRunningIt(vm));
        ReflectionTestUtils.setField(vm, "state", State.Running);
        assertNull(virtualMachineManagerImpl.migrationSourceThatMayBeRunningIt(vm));
    }

    /**
     * A stalled instance whose forced cleanup succeeds is Stopped. advanceStop() must return there rather than go on
     * to the StopCommand path, which requires Stopping and would fail the stop of an instance it had just stopped.
     */
    private VMInstanceVO startingVmWhoseCleanupSucceeds(final Status hostStatus) throws Exception {
        VMInstanceVO vm = startingVmOnHost(hostStatus);
        doReturn(new Pair<>(true, null)).when(virtualMachineManagerImpl).cleanup(any(), any(), any(), any(), eq(true));
        Mockito.doAnswer(invocation -> {
            ReflectionTestUtils.setField(vm, "state", State.Stopped);
            return true;
        }).when(virtualMachineManagerImpl).changeState(vm, VirtualMachine.Event.AgentReportStopped, null, null, ItWorkVO.Step.Done);
        return vm;
    }

    @Test
    public void explicitForcedStopOfAStalledInstanceSucceedsOnceCleanedUp() throws Exception {
        VMInstanceVO vm = startingVmWhoseCleanupSucceeds(Status.Up);

        virtualMachineManagerImpl.advanceStop(vm, true, false);

        assertEquals(State.Stopped, vm.getState());
        verify(virtualMachineManagerImpl).changeState(vm, VirtualMachine.Event.AgentReportStopped, null, null, ItWorkVO.Step.Done);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    @Test
    public void destroyStopOfAStalledInstanceSucceedsOnceCleanedUp() throws Exception {
        VMInstanceVO vm = startingVmWhoseCleanupSucceeds(Status.Down);

        virtualMachineManagerImpl.advanceStop(vm, true, true);

        assertEquals(State.Stopped, vm.getState());
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    @Test
    public void advanceStopQueuesTheFlagOnTheStopJob() throws Exception {
        final AsyncJobExecutionContext jobContext = mock(AsyncJobExecutionContext.class);
        final VmWorkJobVO workJob = mock(VmWorkJobVO.class);
        final String commandName = VmWorkStop.class.getName();
        doReturn(new Pair<VmWorkJobVO, Long>(null, 1L)).when(virtualMachineManagerImpl)
                .retrievePendingWorkJob(Mockito.<Long>isNull(), eq("vm-uuid"), Mockito.<VirtualMachine.Type>isNull(), eq(commandName));
        doReturn(new Pair<VmWorkJobVO, VmWork>(workJob, new VmWork(1L, 1L, 1L, "VirtualMachineManagerImpl"))).when(virtualMachineManagerImpl)
                .createWorkJobAndWorkInfo(commandName, VmWorkJobVO.Step.Prepare, 1L);
        final ArgumentCaptor<VmWork> queued = ArgumentCaptor.forClass(VmWork.class);
        doThrow(new CloudRuntimeException("queued")).when(virtualMachineManagerImpl).setCmdInfoAndSubmitAsyncJob(eq(workJob), queued.capture(), eq(1L));

        try (MockedStatic<AsyncJobExecutionContext> ignored = Mockito.mockStatic(AsyncJobExecutionContext.class)) {
            ignored.when(AsyncJobExecutionContext::getCurrentExecutionContext).thenReturn(jobContext);
            when(jobContext.isJobDispatchedBy(VmWorkConstants.VM_WORK_JOB_DISPATCHER)).thenReturn(false);

            assertThrows(CloudRuntimeException.class, () -> virtualMachineManagerImpl.advanceStop("vm-uuid", true, true));
        }

        final VmWorkStop work = (VmWorkStop) queued.getValue();
        assertTrue(work.isCleanup());
        assertTrue(work.isReleaseOnlyIfHostIsGone());
    }

    @Test
    public void advanceStopInsideAVmWorkJobPassesTheFlagOn() throws Exception {
        final AsyncJobExecutionContext jobContext = mock(AsyncJobExecutionContext.class);
        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).advanceStop(any(VMInstanceVO.class), anyBoolean(), anyBoolean());

        try (MockedStatic<AsyncJobExecutionContext> ignored = Mockito.mockStatic(AsyncJobExecutionContext.class)) {
            ignored.when(AsyncJobExecutionContext::getCurrentExecutionContext).thenReturn(jobContext);
            when(jobContext.isJobDispatchedBy(VmWorkConstants.VM_WORK_JOB_DISPATCHER)).thenReturn(true);

            virtualMachineManagerImpl.advanceStop("vm-uuid", true, true);
        }

        verify(virtualMachineManagerImpl).advanceStop(vmInstanceMock, true, true);
    }

    @Test
    public void theStopJobHandlerPassesTheFlagOn() throws Exception {
        when(_entityMgr.findById(VMInstanceVO.class, 1L)).thenReturn(vmInstanceMock);
        when(vmInstanceMock.getUuid()).thenReturn("vm-uuid");
        when(vmInstanceDaoMock.findByUuid("vm-uuid")).thenReturn(vmInstanceMock);
        doNothing().when(virtualMachineManagerImpl).advanceStop(any(VMInstanceVO.class), anyBoolean(), anyBoolean());

        ReflectionTestUtils.invokeMethod(virtualMachineManagerImpl, "orchestrateStop",
                new VmWorkStop(new VmWork(1L, 1L, 1L, "VirtualMachineManagerImpl"), true, true));

        verify(virtualMachineManagerImpl).advanceStop(vmInstanceMock, true, true);
    }

    @Test
    public void theFlagSurvivesJobSerialization() {
        final VmWork base = new VmWork(1L, 1L, 1L, "VirtualMachineManagerImpl");
        VmWorkStop work = VmWorkSerializer.deserialize(VmWorkStop.class, VmWorkSerializer.serialize(new VmWorkStop(base, true, true)));
        assertTrue(work.isCleanup());
        assertTrue(work.isReleaseOnlyIfHostIsGone());

        work = VmWorkSerializer.deserialize(VmWorkStop.class, VmWorkSerializer.serialize(new VmWorkStop(base, true)));
        assertTrue(work.isCleanup());
        assertFalse(work.isReleaseOnlyIfHostIsGone());
    }

    @Test
    public void isVmRunningOnReportsAPoweredOnVmOnTheHost() throws Exception {
        when(vmInstanceMock.getInstanceName()).thenReturn("i-2-3-VM");
        when(agentManagerMock.send(eq(2L), any(CheckVirtualMachineCommand.class)))
                .thenReturn(new CheckVirtualMachineAnswer(new CheckVirtualMachineCommand("i-2-3-VM"), VirtualMachine.PowerState.PowerOn, 1));
        assertTrue(virtualMachineManagerImpl.isVmRunningOn(vmInstanceMock, 2L));

        when(agentManagerMock.send(eq(2L), any(CheckVirtualMachineCommand.class)))
                .thenReturn(new CheckVirtualMachineAnswer(new CheckVirtualMachineCommand("i-2-3-VM"), VirtualMachine.PowerState.PowerOff, 0));
        assertFalse(virtualMachineManagerImpl.isVmRunningOn(vmInstanceMock, 2L));

        when(agentManagerMock.send(eq(2L), any(CheckVirtualMachineCommand.class))).thenThrow(new AgentUnavailableException(2L));
        assertFalse(virtualMachineManagerImpl.isVmRunningOn(vmInstanceMock, 2L));
    }

    @Test
    public void checkVmOnHostAfterMigrationRepeatsTheCheckRefusedByALateCancel() throws Exception {
        // the cancel's one refused command landed on the post-migration check: the VM has moved, the check is asked again
        doThrow(OperationCancelledException.updateCmdsNotSent(new Command[] {new CheckVirtualMachineCommand("i-2-3-VM")}, 2L, 42L))
                .doReturn(true).when(virtualMachineManagerImpl).checkVmOnHost(vmInstanceMock, 2L);

        assertTrue(virtualMachineManagerImpl.checkVmOnHostAfterMigration(vmInstanceMock, 2L));
        verify(virtualMachineManagerImpl, times(2)).checkVmOnHost(vmInstanceMock, 2L);
    }

    private void mockRunningInstanceReportedByAnotherHost(final HypervisorType hypervisorType) {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHypervisorType()).thenReturn(hypervisorType);
        when(vmInstanceMock.getHostId()).thenReturn(1L);
        when(vmInstanceMock.getPowerHostId()).thenReturn(2L);
    }

    /**
     * Both the host the instance is recorded on and the host that reported it say it is running: the reported copy is
     * a duplicate. It is stopped there and the instance stays on its recorded host.
     */
    @Test
    public void testHandlePowerOnReport_duplicateOnReportingHostIsStoppedAndNotFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        com.cloud.agent.api.Answer answer = mock(com.cloud.agent.api.Answer.class);
        when(answer.getResult()).thenReturn(true);
        when(agentManagerMock.send(eq(2L), any(StopCommand.class))).thenReturn(answer);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(agentManagerMock, times(1)).send(eq(2L), any(StopCommand.class));
        verify(agentManagerMock, never()).send(eq(1L), any(StopCommand.class));
        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
        verify(alertManagerMock, never()).sendAlert(any(), anyLong(), any(), anyString(), anyString());
    }

    /**
     * The duplicate is destroyed, not shut down: a guest that is shutting down keeps writing to the volumes the
     * other copy is using.
     */
    @Test
    public void testHandlePowerOnReport_duplicateIsStoppedWithForce() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        when(vmInstanceMock.getInstanceName()).thenReturn("i-2-3-VM");
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(new StopCommand(vmInstanceMock, false, false)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(agentManagerMock).send(eq(2L), Mockito.<StopCommand>argThat(cmd -> cmd.isForceStop() && !cmd.checkBeforeCleanup()));
    }

    /**
     * The duplicate could not be stopped: an alert is raised and the instance still stays on its recorded host.
     */
    @Test
    public void testHandlePowerOnReport_duplicateThatCannotBeStoppedRaisesAlert() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        when(agentManagerMock.send(eq(2L), any(StopCommand.class))).thenThrow(new AgentUnavailableException("down", 2L));

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(alertManagerMock, times(1)).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_SYNC), anyLong(), any(), anyString(), anyString());
        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
    }

    /**
     * The recorded host no longer runs the instance: this is an out of band migration and is followed as before.
     */
    @Test
    public void testHandlePowerOnReport_outOfBandMigrationIsFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOff).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 2L);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    /**
     * The reporting host does not confirm the instance as running and the recorded host does not run it either:
     * nothing is stopped and the report is followed as before.
     */
    @Test
    public void testHandlePowerOnReport_copyNotConfirmedRunningOnReportingHostIsNotStopped() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerUnknown).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOff).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 2L);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    /**
     * The reporting host does not confirm the instance as running, as for a paused second copy or the paused
     * destination of a live migration still in progress, and the recorded host runs it: the instance is not moved to
     * the reporting host and nothing is stopped.
     */
    @Test
    public void testHandlePowerOnReport_copyNotConfirmedRunningIsNotFollowedWhileRecordedHostRunsTheInstance() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerUnknown).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    @Test
    public void testHandlePowerOnReport_otherHypervisorsFollowTheReportWithoutChecking() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.VMware);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).getVmPowerStateOn(any(), anyLong());
        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 2L);
    }

    @Test
    public void testHandlePowerOnReport_reportFromRecordedHostIsNotChecked() throws Exception {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHostId()).thenReturn(1L);
        when(vmInstanceMock.getPowerHostId()).thenReturn(1L);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).getVmPowerStateOn(any(), anyLong());
        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 1L);
    }

    /**
     * The alert for a copy that is left running is raised once, not with every report.
     */
    @Test
    public void testHandlePowerOnReport_duplicateThatCannotBeStoppedRaisesAlertOnce() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        when(agentManagerMock.send(eq(2L), any(StopCommand.class))).thenThrow(new AgentUnavailableException("down", 2L));

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);
        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(agentManagerMock, times(2)).send(eq(2L), any(StopCommand.class));
        verify(alertManagerMock, times(1)).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_SYNC), anyLong(), any(), anyString(), anyString());
    }

    /**
     * The recorded host gave no answer and is not down: nothing is known about its copy, so the instance is not
     * moved and nothing is stopped.
     */
    @Test
    public void testHandlePowerOnReport_recordedHostWithoutAnswerIsNotFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(null).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(false).when(virtualMachineManagerImpl).isHostGone(1L);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
        verify(vmInstanceDaoMock, times(1)).resetVmPowerStateTracking(anyLong());
    }

    /**
     * The recorded host gave no answer because it is down or removed: the report is followed as before.
     */
    @Test
    public void testHandlePowerOnReport_recordedHostGoneIsFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(null).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(true).when(virtualMachineManagerImpl).isHostGone(1L);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 2L);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    /**
     * The agent answers the stop as successful but with error details, as the KVM agent does when destroying the
     * domain failed: the copy is treated as still running and an alert is raised.
     */
    @Test
    public void testHandlePowerOnReport_stopAnsweredWithErrorDetailsRaisesAlert() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        com.cloud.agent.api.Answer answer = mock(com.cloud.agent.api.Answer.class);
        when(answer.getResult()).thenReturn(true);
        when(answer.getDetails()).thenReturn("Failed to destroy the domain");
        when(agentManagerMock.send(eq(2L), any(StopCommand.class))).thenReturn(answer);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(alertManagerMock, times(1)).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_SYNC), anyLong(), any(), anyString(), anyString());
        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
    }

    /**
     * Copies on two hosts that both can not be stopped, reported in turn: one alert per host, not one per report.
     */
    @Test
    public void testHandlePowerOnReport_copiesOnTwoHostsRaiseOneAlertPerHost() throws Exception {
        when(vmInstanceMock.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmInstanceMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vmInstanceMock.getHostId()).thenReturn(1L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(eq(vmInstanceMock), anyLong());
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        when(agentManagerMock.send(anyLong(), any(StopCommand.class))).thenThrow(new AgentUnavailableException("down", 2L));

        for (final long reportingHostId : new long[] {2L, 3L, 2L, 3L}) {
            when(vmInstanceMock.getPowerHostId()).thenReturn(reportingHostId);
            virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);
        }

        verify(alertManagerMock, times(2)).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_SYNC), anyLong(), any(), anyString(), anyString());
    }

    /**
     * The reporting host does not confirm the instance as running and the recorded host, still Up, does not answer:
     * the instance is not moved and the next report is handled again.
     */
    @Test
    public void testHandlePowerOnReport_copyNotConfirmedRunningAndRecordedHostWithoutAnswerIsNotFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerUnknown).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(null).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(false).when(virtualMachineManagerImpl).isHostGone(1L);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
        verify(vmInstanceDaoMock, times(1)).resetVmPowerStateTracking(anyLong());
    }

    /**
     * The reporting host does not confirm the instance as running and the recorded host is down or removed: the
     * report is followed as before.
     */
    @Test
    public void testHandlePowerOnReport_copyNotConfirmedRunningAndRecordedHostGoneIsFollowed() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerUnknown).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(null).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(true).when(virtualMachineManagerImpl).isHostGone(1L);
        doReturn(true).when(virtualMachineManagerImpl).stateTransitTo(any(), any(VirtualMachine.Event.class), any());

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, times(1)).stateTransitTo(vmInstanceMock, VirtualMachine.Event.FollowAgentPowerOnReport, 2L);
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }

    /**
     * A copy that could not be stopped: the power state tracking is reset, so the next report of the reporting host
     * is handled and the stop is retried.
     */
    @Test
    public void testHandlePowerOnReport_duplicateThatCannotBeStoppedResetsTracking() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);
        doReturn(mock(StopCommand.class)).when(virtualMachineManagerImpl).buildStopCommand(any(), any(), eq(false));
        when(agentManagerMock.send(eq(2L), any(StopCommand.class))).thenThrow(new AgentUnavailableException("down", 2L));

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(vmInstanceDaoMock, times(1)).resetVmPowerStateTracking(anyLong());
    }

    /**
     * The reporting host gives no answer and the recorded host runs the instance: the instance is not moved and
     * nothing is stopped.
     */
    @Test
    public void testHandlePowerOnReport_reportingHostWithoutAnswerIsNotFollowedWhileRecordedHostRunsTheInstance() throws Exception {
        mockRunningInstanceReportedByAnotherHost(HypervisorType.KVM);
        doReturn(null).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 2L);
        doReturn(VirtualMachine.PowerState.PowerOn).when(virtualMachineManagerImpl).getVmPowerStateOn(vmInstanceMock, 1L);

        virtualMachineManagerImpl.handlePowerOnReportWithNoPendingJobsOnVM(vmInstanceMock);

        verify(virtualMachineManagerImpl, never()).stateTransitTo(any(), any(VirtualMachine.Event.class), any());
        verify(agentManagerMock, never()).send(anyLong(), any(StopCommand.class));
    }
}
