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
package com.cloud.network.element;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.HandleConfigDriveIsoAnswer;
import com.cloud.agent.api.HandleConfigDriveIsoCommand;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.deploy.DeployDestination;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.network.Network;
import com.cloud.network.NetworkModelImpl;
import com.cloud.network.Networks;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkServiceMapDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.GuestOSCategoryVO;
import com.cloud.storage.GuestOSVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.GuestOSCategoryDao;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.user.Account;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateListener;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.utils.net.Ip;
import com.cloud.vm.Nic;
import com.cloud.vm.NicProfile;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;
import com.cloud.vm.VirtualMachineProfileImpl;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.google.common.collect.Maps;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreManager;
import org.apache.cloudstack.engine.subsystem.api.storage.EndPoint;
import org.apache.cloudstack.engine.subsystem.api.storage.EndPointSelector;
import org.apache.cloudstack.engine.subsystem.api.storage.ZoneScope;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.storage.configdrive.ConfigDrive;
import org.apache.cloudstack.storage.configdrive.ConfigDriveBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class ConfigDriveNetworkElementTest {

    public static final String CLOUD_ID = "xx";
    public static final String PUBLIC_KEY = "publicKey";
    public static final String PASSWORD = "password";
    public static final long NETWORK_ID = 1L;
    private final long DATACENTERID = NETWORK_ID;
    private final String ZONENAME = "zone1";
    private final String VMINSTANCENAME = "i-x-y";
    private final String VMHOSTNAME = "vm-hostname";
    private final String VMOFFERING = "custom_instance";
    private final long VMID = 30L;
    private final String VMUSERDATA = "H4sIABCvw1oAAystTi1KSSxJ5AIAUPllwQkAAAA=";
    private final long SOID = 31L;
    private final long HOSTID = NETWORK_ID;
    private final long DOMAINID = 1L;
    private final long STOREID = 5L;
    private final long STOREAGENTID = 8L;
    private final long SAVEDSTOREID = 6L;
    private final long SAVEDSTOREAGENTID = 7L;
    private final long POOLID = 9L;

    @Mock private DataCenter dataCenter;
    @Mock private ConfigurationDao _configDao;
    @Mock private DataCenterDao _dcDao;
    @Mock private DataStoreManager _dataStoreMgr;
    @Mock private GuestOSCategoryDao _guestOSCategoryDao ;
    @Mock private GuestOSDao _guestOSDao;
    @Mock private HostDao _hostDao;
    @Mock private ServiceOfferingDao _serviceOfferingDao;
    @Mock private UserVmDao _vmDao;
    @Mock private VolumeDao _volumeDao;
    @Mock private VMInstanceDao _vmInstanceDao;
    @Mock private VMInstanceDetailsDao _vmInstanceDetailsDao;
    @Mock private NetworkDao _networkDao;
    @Mock private NetworkServiceMapDao _ntwkSrvcDao;
    @Mock private IPAddressDao _ipAddressDao;
    @Mock private DomainDao _domainDao;

    @Mock private DataCenterVO dataCenterVO;
    @Mock private DataStore dataStore;
    @Mock private DataStore savedStore;
    @Mock private DataStore primaryStore;
    @Mock private DataStoreTO storeTO;
    @Mock private DataStoreTO savedStoreTO;
    @Mock private DataStoreTO primaryStoreTO;
    @Mock private EndPoint savedStoreEndpoint;
    @Mock private DeployDestination deployDestination;
    @Mock private EndPoint endpoint;
    @Mock private EndPointSelector _ep;
    @Mock private GuestOSCategoryVO guestOSCategoryVo;
    @Mock private GuestOSVO guestOSVO;
    @Mock private HostVO hostVO;
    @Mock private NetworkVO network;
    @Mock private Nic nic;
    @Mock private NicProfile nicp;
    @Mock private ServiceOfferingVO serviceOfferingVO;
    @Mock private UserVmVO virtualMachine;
    @Mock private IPAddressVO publicIp;
    @Mock private AgentManager agentManager;
    @Mock private CallContext callContextMock;
    @Mock private DomainVO domainVO;
    @Mock private NetworkOrchestrationService _networkOrchestrationService;

    @Spy @InjectMocks
    private ConfigDriveNetworkElement _configDrivesNetworkElement = new ConfigDriveNetworkElement();
    @InjectMocks @Spy private NetworkModelImpl _networkModel;

    private AutoCloseable closeable;

    @Before
    public void setUp() throws NoSuchFieldException, IllegalAccessException {
        closeable = MockitoAnnotations.openMocks(this);

        _configDrivesNetworkElement._networkModel = _networkModel;
        _configDrivesNetworkElement._networkMgr = _networkModel;

        when(_dataStoreMgr.getImageStoreWithFreeCapacity(DATACENTERID)).thenReturn(dataStore);
        when(_ep.select(dataStore)).thenReturn(endpoint);
        when(_vmDao.findById(VMID)).thenReturn(virtualMachine);
        when(_vmInstanceDao.findById(VMID)).thenReturn(virtualMachine);
        when(_dcDao.findById(DATACENTERID)).thenReturn(dataCenterVO);
        when(_domainDao.findById(DOMAINID)).thenReturn(domainVO);
        doReturn(nic).when(_networkModel).getDefaultNic(VMID);
        when(_serviceOfferingDao.findByIdIncludingRemoved(VMID, SOID)).thenReturn(serviceOfferingVO);
        when(_guestOSDao.findById(Mockito.anyLong())).thenReturn(guestOSVO);
        when(_guestOSCategoryDao.findById(Mockito.anyLong())).thenReturn(guestOSCategoryVo);
        when(_configDao.getValue("cloud.identifier")).thenReturn(CLOUD_ID);
        when(guestOSCategoryVo.getName()).thenReturn("Linux");
        when(dataCenterVO.getName()).thenReturn(ZONENAME);
        when(serviceOfferingVO.getDisplayText()).thenReturn(VMOFFERING);
        when(guestOSVO.getCategoryId()).thenReturn(0L);
        when(virtualMachine.getGuestOSId()).thenReturn(0L);
        when(virtualMachine.getHostId()).thenReturn(0L);
        when(virtualMachine.getType()).thenReturn(VirtualMachine.Type.User);
        when(virtualMachine.getId()).thenReturn(VMID);
        when(virtualMachine.getServiceOfferingId()).thenReturn(SOID);
        when(virtualMachine.getDataCenterId()).thenReturn(DATACENTERID);
        when(virtualMachine.getInstanceName()).thenReturn(VMINSTANCENAME);
        when(virtualMachine.getUserData()).thenReturn(VMUSERDATA);
        when(virtualMachine.getHostName()).thenReturn(VMHOSTNAME);
        when(virtualMachine.getDomainId()).thenReturn(DOMAINID);
        when(dataCenter.getId()).thenReturn(DATACENTERID);
        when(deployDestination.getHost()).thenReturn(hostVO);
        when(deployDestination.getDataCenter()).thenReturn(dataCenter);
        when(hostVO.getId()).thenReturn(HOSTID);
        when(nic.getNetworkId()).thenReturn(NETWORK_ID);
        when(network.getId()).thenReturn(NETWORK_ID);
        when(_networkModel.getNetwork(NETWORK_ID)).thenReturn(network);
        //when(_networkModel.getUserDataUpdateProvider(network)).thenReturn(_configDrivesNetworkElement);

        doReturn(_configDrivesNetworkElement.getProvider().getName()).when(_ntwkSrvcDao).getProviderForServiceInNetwork(NETWORK_ID, Network.Service.UserData);

        _networkModel.setNetworkElements(Arrays.asList(_configDrivesNetworkElement));
        _networkModel.start();

    }

    @After
    public void tearDown() throws Exception {
        closeable.close();
    }

    @Test
    public void testCanHandle() throws InsufficientCapacityException, ResourceUnavailableException {
        final NetworkOfferingVO ntwkoffer = mock(NetworkOfferingVO.class);
        when(ntwkoffer.getTrafficType()).thenReturn(Networks.TrafficType.Guest);
        assertTrue(_configDrivesNetworkElement.implement(null, ntwkoffer, null,null));

        when(ntwkoffer.getTrafficType()).thenReturn(Networks.TrafficType.Public);
        assertFalse(_configDrivesNetworkElement.implement(null, ntwkoffer, null, null));
    }

    @Test
    public void testExpunge() throws NoTransitionException, NoSuchFieldException, IllegalAccessException {
        final StateMachine2<VirtualMachine.State, VirtualMachine.Event, VirtualMachine> stateMachine = VirtualMachine.State.getStateMachine();

        final Field listenersField = StateMachine2.class.getDeclaredField("_listeners");
        listenersField.setAccessible(true);
        List<StateListener<VirtualMachine.State, VirtualMachine.Event, VirtualMachine>> listeners =
                (List<StateListener<VirtualMachine.State, VirtualMachine.Event, VirtualMachine>>)listenersField.get(stateMachine);

        listeners.clear();

        _configDrivesNetworkElement.start();

        when(virtualMachine.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(_vmInstanceDao.updateState(VirtualMachine.State.Stopped, VirtualMachine.Event.ExpungeOperation, VirtualMachine.State.Expunging, virtualMachine, null)).thenReturn(true);

        final HandleConfigDriveIsoAnswer answer = mock(HandleConfigDriveIsoAnswer.class);
        when(agentManager.easySend(Mockito.anyLong(), Mockito.any(HandleConfigDriveIsoCommand.class))).thenReturn(answer);
        when(answer.getResult()).thenReturn(true);

        stateMachine.transitTo(virtualMachine, VirtualMachine.Event.ExpungeOperation, null, _vmInstanceDao);

        ArgumentCaptor<HandleConfigDriveIsoCommand> commandCaptor = ArgumentCaptor.forClass(HandleConfigDriveIsoCommand.class);
        verify(agentManager, times(1)).easySend(Mockito.anyLong(), commandCaptor.capture());
        HandleConfigDriveIsoCommand deleteCommand = commandCaptor.getValue();

        assertThat(deleteCommand.isCreate(), is(false));

    }

    @Test
    public void testRelease() {
        VirtualMachineProfile profile = new VirtualMachineProfileImpl(virtualMachine, null, serviceOfferingVO, null, null);
        assertTrue(_configDrivesNetworkElement.release(network, nicp, profile, null));
    }

    @Test
    public void testGetCapabilities () {
        assertThat(_configDrivesNetworkElement.getCapabilities(), hasEntry(Network.Service.UserData, null));
    }

    @Test
    public void testAddPasswordAndUserData() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored1 = Mockito.mockStatic(ConfigDriveBuilder.class); MockedStatic<CallContext> ignored2 = Mockito.mockStatic(CallContext.class)) {
            Mockito.when(CallContext.current()).thenReturn(callContextMock);
            Mockito.doReturn(Mockito.mock(Account.class)).when(callContextMock).getCallingAccount();

            final HandleConfigDriveIsoAnswer answer = mock(HandleConfigDriveIsoAnswer.class);
            final VMInstanceDetailVO vmInstanceDetailVO = mock(VMInstanceDetailVO.class);
            when(network.getTrafficType()).thenReturn(Networks.TrafficType.Guest);
            when(virtualMachine.getUuid()).thenReturn("vm-uuid");
            when(vmInstanceDetailVO.getValue()).thenReturn(PUBLIC_KEY);
            when(nicp.getIPv4Address()).thenReturn("192.168.111.111");
            when(_vmInstanceDetailsDao.findDetail(Mockito.anyLong(), Mockito.anyString())).thenReturn(vmInstanceDetailVO);
            when(_ipAddressDao.findByAssociatedVmId(VMID)).thenReturn(publicIp);
            when(publicIp.getAddress()).thenReturn(new Ip("7.7.7.7"));
            when(_hostDao.findById(virtualMachine.getHostId())).thenReturn(hostVO);
            when(_hostDao.findById(virtualMachine.getHostId()).getName()).thenReturn("dest-hyp-host-name");

            Map<VirtualMachineProfile.Param, Object> parms = Maps.newHashMap();
            parms.put(VirtualMachineProfile.Param.VmPassword, PASSWORD);
            parms.put(VirtualMachineProfile.Param.VmSshPubKey, PUBLIC_KEY);
            VirtualMachineProfile profile = new VirtualMachineProfileImpl(virtualMachine, null, serviceOfferingVO, null, parms);
            profile.setConfigDriveLabel("testlabel");
            assertTrue(_configDrivesNetworkElement.addPasswordAndUserdata(
                    network, nicp, profile, deployDestination, null));
        }
    }

    @Test
    public void testCreateConfigDriveIso() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored1 = Mockito.mockStatic(ConfigDriveBuilder.class); MockedStatic<CallContext> ignored2 = Mockito.mockStatic(CallContext.class)) {
            Mockito.when(CallContext.current()).thenReturn(callContextMock);
            Mockito.when(ConfigDriveBuilder.buildConfigDrive(Mockito.anyList(), Mockito.anyList(), Mockito.anyString(), Mockito.anyString(), Mockito.anyMap(), Mockito.anyMap())).thenReturn("content");

            final HandleConfigDriveIsoAnswer answer = mock(HandleConfigDriveIsoAnswer.class);
            when(agentManager.easySend(Mockito.anyLong(), Mockito.any(HandleConfigDriveIsoCommand.class))).thenReturn(answer);
            when(answer.getResult()).thenReturn(true);
            when(answer.getConfigDriveLocation()).thenReturn(NetworkElement.Location.PRIMARY);
            when(virtualMachine.getUuid()).thenReturn("vm-uuid");

            Map<VirtualMachineProfile.Param, Object> parms = Maps.newHashMap();
            parms.put(VirtualMachineProfile.Param.VmPassword, PASSWORD);
            parms.put(VirtualMachineProfile.Param.VmSshPubKey, PUBLIC_KEY);
            VirtualMachineProfile profile = new VirtualMachineProfileImpl(virtualMachine, null, serviceOfferingVO, null, parms);
            profile.setConfigDriveLabel("testlabel");
            profile.setVmData(Collections.emptyList());
            assertTrue(_configDrivesNetworkElement.createConfigDriveIso(nicp, profile, deployDestination, null));

            ArgumentCaptor<HandleConfigDriveIsoCommand> commandCaptor = ArgumentCaptor.forClass(HandleConfigDriveIsoCommand.class);
            verify(agentManager, times(1)).easySend(Mockito.anyLong(), commandCaptor.capture());
            HandleConfigDriveIsoCommand createCommand = commandCaptor.getValue();

            assertTrue(createCommand.isCreate());
            assertTrue(createCommand.getIsoData().length() > 0);
            assertTrue(createCommand.getIsoFile().equals(ConfigDrive.createConfigDrivePath(profile.getInstanceName())));
        }
    }

    @Test
    public void testCreateConfigDriveIsoSavesImageStore() throws Exception {
        mockImageStores();

        createConfigDriveIso(NetworkElement.Location.SECONDARY);

        verifySavedImageStores(String.valueOf(STOREID));
    }

    @Test
    public void testCreateConfigDriveIsoSavesImageStoreWhenAnswerIsLost() {
        mockSavedImageStores("");

        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            assertThrows(CloudRuntimeException.class, () -> _configDrivesNetworkElement.createConfigDriveIso(nicp, createProfile(), deployDestination, null));
        }

        verifySavedImageStores(String.valueOf(STOREID));
    }

    @Test
    public void testCreateConfigDriveIsoDoesNotSaveImageStoreWhenNotOnSecondary() throws Exception {
        when(dataStore.getRole()).thenReturn(DataStoreRole.Primary);

        createConfigDriveIso(NetworkElement.Location.PRIMARY);

        verify(_vmInstanceDetailsDao, never()).addDetail(Mockito.anyLong(), Mockito.eq(VmDetailConstants.CONFIG_DRIVE_STORES), Mockito.anyString(), Mockito.anyBoolean());
    }

    @Test
    public void testReleaseDeletesConfigDriveIsoFromAllSavedImageStores() {
        mockSavedImageStores(STOREID + "," + SAVEDSTOREID);
        mockAgentAnswer();

        assertTrue(release());

        verifyDeleteSent(STOREAGENTID, storeTO);
        verifyDeleteSent(SAVEDSTOREAGENTID, savedStoreTO);
        verifySavedImageStores("");
    }

    @Test
    public void testReleaseKeepsImageStoreSavedWhenDeletionFails() {
        mockSavedImageStores(SAVEDSTOREID + "," + STOREID);
        mockAgentAnswer();
        when(agentManager.easySend(Mockito.eq(SAVEDSTOREAGENTID), Mockito.any(HandleConfigDriveIsoCommand.class))).thenReturn(new Answer(null, false, "image store is not available"));

        assertFalse(release());

        verifyDeleteSent(STOREAGENTID, storeTO);
        verifySavedImageStores(String.valueOf(SAVEDSTOREID));
    }

    @Test
    public void testReleaseDoesNotSendCommandWhenConfigDriveIsoIsAlreadyDeleted() {
        mockSavedImageStores("");

        assertTrue(release());

        verify(agentManager, never()).easySend(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testReleaseIgnoresRemovedImageStore() {
        mockSavedImageStores(String.valueOf(SAVEDSTOREID));
        when(_dataStoreMgr.getImageStoresByScope(Mockito.any(ZoneScope.class))).thenReturn(List.of(dataStore));

        assertTrue(release());

        verify(agentManager, never()).easySend(Mockito.anyLong(), Mockito.any());
        verifySavedImageStores("");
    }

    @Test
    public void testReleaseUsesStoreWithFreeCapacityWhenNoImageStoreIsSaved() {
        mockImageStores();
        mockAgentAnswer();

        assertTrue(release());

        verifyDeleteSent(STOREAGENTID, storeTO);
        verify(_vmInstanceDetailsDao, never()).addDetail(Mockito.anyLong(), Mockito.eq(VmDetailConstants.CONFIG_DRIVE_STORES), Mockito.anyString(), Mockito.anyBoolean());
    }

    @Test
    public void testExpungeIsNotBlockedWhenNoImageStoreIsSavedAndDeletionFails() {
        mockImageStores();
        HandleConfigDriveIsoAnswer answer = mockAgentAnswer();
        when(answer.getResult()).thenReturn(false);

        assertFalse(expunge());

        verifyDeleteSent(STOREAGENTID, storeTO);
    }

    @Test
    public void testExpungeDeletesConfigDriveIsoFromSavedImageStoreWhenItIsNowOnPrimary() {
        mockSavedImageStores(String.valueOf(SAVEDSTOREID));
        mockConfigDriveOnPrimary();
        mockAgentAnswer();

        assertTrue(expunge());

        verifyDeleteSent(SAVEDSTOREAGENTID, savedStoreTO);
        verifyDeleteSent(HOSTID, primaryStoreTO);
        assertEquals(60, getSentCommand(SAVEDSTOREAGENTID).getWait());
        assertEquals(0, getSentCommand(HOSTID).getWait());
        verifySavedImageStores("");
    }

    @Test
    public void testExpungeDeletesConfigDriveIsoLeftByAFailedStop() throws Exception {
        mockImageStores();
        AtomicReference<String> savedStoreIds = new AtomicReference<>(String.valueOf(SAVEDSTOREID));
        when(_vmInstanceDetailsDao.findDetail(VMID, VmDetailConstants.CONFIG_DRIVE_STORES)).thenAnswer(invocation ->
                new VMInstanceDetailVO(VMID, VmDetailConstants.CONFIG_DRIVE_STORES, savedStoreIds.get(), false));
        doAnswer(invocation -> {
            savedStoreIds.set(invocation.getArgument(2));
            return null;
        }).when(_vmInstanceDetailsDao).addDetail(Mockito.eq(VMID), Mockito.eq(VmDetailConstants.CONFIG_DRIVE_STORES), Mockito.anyString(), Mockito.eq(false));

        // The image store is not available when the Instance is stopped
        when(_ep.select(savedStore)).thenReturn(null);
        assertFalse(release());
        assertEquals(String.valueOf(SAVEDSTOREID), savedStoreIds.get());

        // The Instance is started with its config drive ISO on another image store
        createConfigDriveIso(NetworkElement.Location.SECONDARY);
        assertEquals(SAVEDSTOREID + "," + STOREID, savedStoreIds.get());

        // It can't be expunged until the first image store is available again
        assertThrows(CloudRuntimeException.class, this::expunge);
        assertEquals(String.valueOf(SAVEDSTOREID), savedStoreIds.get());

        when(_ep.select(savedStore)).thenReturn(savedStoreEndpoint);
        assertTrue(expunge());
        verifyDeleteSent(SAVEDSTOREAGENTID, savedStoreTO);
        assertEquals("", savedStoreIds.get());
    }

    @Test
    public void testPrepareMigrationSavesNewImageStoreAndKeepsPreviousOne() throws Exception {
        mockSavedImageStores(String.valueOf(SAVEDSTOREID));

        HandleConfigDriveIsoCommand createCommand = prepareMigrationAndGetCreateCommand(STOREAGENTID);

        assertTrue(createCommand.isCreate());
        assertSame(storeTO, createCommand.getDestStore());
        verifySavedImageStores(SAVEDSTOREID + "," + STOREID);
    }

    private void mockImageStores() {
        Mockito.lenient().when(dataStore.getId()).thenReturn(STOREID);
        Mockito.lenient().when(dataStore.getTO()).thenReturn(storeTO);
        Mockito.lenient().when(endpoint.getId()).thenReturn(STOREAGENTID);
        Mockito.lenient().when(savedStore.getId()).thenReturn(SAVEDSTOREID);
        Mockito.lenient().when(savedStore.getTO()).thenReturn(savedStoreTO);
        Mockito.lenient().when(_ep.select(savedStore)).thenReturn(savedStoreEndpoint);
        Mockito.lenient().when(savedStoreEndpoint.getId()).thenReturn(SAVEDSTOREAGENTID);
        Mockito.lenient().when(dataStore.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.lenient().when(savedStore.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.lenient().when(_dataStoreMgr.getImageStoresByScope(Mockito.any(ZoneScope.class))).thenReturn(List.of(dataStore, savedStore));
    }

    private void mockConfigDriveOnPrimary() {
        VolumeVO rootVolume = mock(VolumeVO.class);
        when(rootVolume.getPoolId()).thenReturn(POOLID);
        when(virtualMachine.getHostId()).thenReturn(HOSTID);
        when(_volumeDao.findByInstanceAndType(VMID, Volume.Type.ROOT)).thenReturn(List.of(rootVolume));
        when(_dataStoreMgr.getDataStore(POOLID, DataStoreRole.Primary)).thenReturn(primaryStore);
        when(primaryStore.getRole()).thenReturn(DataStoreRole.Primary);
        when(primaryStore.getTO()).thenReturn(primaryStoreTO);
        when(_vmInstanceDetailsDao.findDetail(VMID, VmDetailConstants.CONFIG_DRIVE_LOCATION)).thenReturn(
                new VMInstanceDetailVO(VMID, VmDetailConstants.CONFIG_DRIVE_LOCATION, NetworkElement.Location.PRIMARY.toString(), false));
    }

    private void mockSavedImageStores(String storeIds) {
        mockImageStores();
        when(_vmInstanceDetailsDao.findDetail(VMID, VmDetailConstants.CONFIG_DRIVE_STORES)).thenReturn(
                new VMInstanceDetailVO(VMID, VmDetailConstants.CONFIG_DRIVE_STORES, storeIds, false));
    }

    private void verifySavedImageStores(String storeIds) {
        verify(_vmInstanceDetailsDao).addDetail(VMID, VmDetailConstants.CONFIG_DRIVE_STORES, storeIds, false);
    }

    private HandleConfigDriveIsoAnswer mockAgentAnswer() {
        HandleConfigDriveIsoAnswer answer = mock(HandleConfigDriveIsoAnswer.class);
        when(agentManager.easySend(Mockito.anyLong(), Mockito.any(HandleConfigDriveIsoCommand.class))).thenReturn(answer);
        when(answer.getResult()).thenReturn(true);
        return answer;
    }

    private HandleConfigDriveIsoCommand getSentCommand(long agentId) {
        ArgumentCaptor<HandleConfigDriveIsoCommand> commandCaptor = ArgumentCaptor.forClass(HandleConfigDriveIsoCommand.class);
        verify(agentManager, times(1)).easySend(Mockito.eq(agentId), commandCaptor.capture());
        return commandCaptor.getValue();
    }

    private void verifyDeleteSent(long agentId, DataStoreTO imageStoreTO) {
        HandleConfigDriveIsoCommand deleteCommand = getSentCommand(agentId);
        assertFalse(deleteCommand.isCreate());
        assertSame(imageStoreTO, deleteCommand.getDestStore());
    }

    private boolean release() {
        when(nicp.isDefaultNic()).thenReturn(true);
        return _configDrivesNetworkElement.release(network, nicp, new VirtualMachineProfileImpl(virtualMachine, null, serviceOfferingVO, null, null), null);
    }

    private boolean expunge() {
        StateMachine2.Transition<VirtualMachine.State, VirtualMachine.Event> transition = new StateMachine2.Transition<>(
                VirtualMachine.State.Destroyed, VirtualMachine.Event.ExpungeOperation, VirtualMachine.State.Expunging, null);
        return _configDrivesNetworkElement.postStateTransitionEvent(transition, virtualMachine, true, null);
    }

    private VirtualMachineProfile createProfile() {
        VirtualMachineProfile profile = new VirtualMachineProfileImpl(virtualMachine, null, serviceOfferingVO, null, Maps.newHashMap());
        profile.setConfigDriveLabel("testlabel");
        profile.setVmData(Collections.emptyList());
        return profile;
    }

    private void createConfigDriveIso(NetworkElement.Location location) throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            HandleConfigDriveIsoAnswer answer = mockAgentAnswer();
            when(answer.getConfigDriveLocation()).thenReturn(location);
            assertTrue(_configDrivesNetworkElement.createConfigDriveIso(nicp, createProfile(), deployDestination, null));
        }
    }

    private HandleConfigDriveIsoCommand prepareMigrationAndGetCreateCommand(long agentId) throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            HandleConfigDriveIsoAnswer answer = mockAgentAnswer();
            when(answer.getConfigDriveLocation()).thenReturn(NetworkElement.Location.SECONDARY);
            VirtualMachineProfile profile = createProfile();
            doReturn(_configDrivesNetworkElement).when(_networkModel).getUserDataUpdateProvider(network);
            doReturn(true).when(_configDrivesNetworkElement).addPasswordAndUserdata(network, nicp, profile, deployDestination, null);
            assertTrue(_configDrivesNetworkElement.prepareMigration(nicp, network, profile, deployDestination, null));
            return getSentCommand(agentId);
        }
    }
}
