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
package org.apache.cloudstack.metrics;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.api.ListHostsUsageHistoryCmd;
import org.apache.cloudstack.api.ListVMsUsageHistoryCmd;
import org.apache.cloudstack.api.ListVolumesUsageHistoryCmd;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.api.response.StatsResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.response.HostMetricsStatsResponse;
import org.apache.cloudstack.response.VmMetricsStatsResponse;
import org.apache.commons.lang3.time.DateUtils;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.HostStatsEntryBase;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.host.Host;
import com.cloud.host.HostStatsVO;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostStatsDao;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VmStatsVO;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VmStatsDao;
import com.google.gson.Gson;
import com.google.gson.JsonObject;


@RunWith(MockitoJUnitRunner.class)
public class MetricsServiceImplTest {

    @Spy
    @InjectMocks
    MetricsServiceImpl spy;

    @Mock
    ListVMsUsageHistoryCmd listVMsUsageHistoryCmdMock;

    @Mock
    UserVmVO userVmVOMock;

    @Mock
    SearchBuilder<UserVmVO> sbMock;

    @Mock
    SearchCriteria<UserVmVO> scMock;

    @Mock
    UserVmDao userVmDaoMock;

    @Mock
    VmStatsDao vmStatsDaoMock;

    @Mock
    AccountManager accountManager;

    @Mock
    VolumeDao volumeDao;

    @Captor
    ArgumentCaptor<String> stringCaptor1, stringCaptor2;

    @Captor
    ArgumentCaptor<Object[]> objectArrayCaptor;

    @Captor
    ArgumentCaptor<SearchCriteria.Op> opCaptor;
    long fakeVmId1 = 1L, fakeVmId2 = 2L;

    Pair<List<? extends VMInstanceVO>, Integer> expectedVmListAndCounter;

    @Mock
    Pair<List<? extends VMInstanceVO>, Integer> expectedVmListAndCounterMock;

    @Mock
    Map<Long,List<VmStatsVO>> vmStatsMapMock;

    @Mock
    VmStatsVO vmStatsVOMock;
    @Mock
    Account mockAccount;
    @Mock
    ListVolumesUsageHistoryCmd listVolumesUsageHistoryCmdMock;
    @Mock
    VolumeVO volumeVOMock;
    @Mock
    SearchBuilder<VolumeVO> volumeSearchBuilderMock;
    @Mock
    SearchCriteria<VolumeVO> volumeSearchCriteriaMock;
    @Mock
    Filter filterMock;
    @Mock
    HostStatsDao hostStatsDaoMock;
    @Mock
    HostVO hostVOMock;

    @Mock
    HostDao hostDaoMock;

    @Mock
    ListHostsUsageHistoryCmd listHostsUsageHistoryCmdMock;


    private void prepareSearchCriteriaWhenUseSetParameters() {
        Mockito.doNothing().when(scMock).setParameters(Mockito.anyString(), Mockito.any());
    }

    private void preparesearchForUserVmsInternalTest() {
        Mockito.when(mockAccount.getType()).thenReturn(Account.Type.NORMAL);
        expectedVmListAndCounter = new Pair<>(Arrays.asList(userVmVOMock), 1);

        Mockito.doReturn(1L).when(listVMsUsageHistoryCmdMock).getStartIndex();
        Mockito.doReturn(2L).when(listVMsUsageHistoryCmdMock).getPageSizeVal();

        Mockito.doReturn(sbMock).when(userVmDaoMock).createSearchBuilder();
        Mockito.doReturn(fakeVmId1).when(userVmVOMock).getId();
        Mockito.doReturn(userVmVOMock).when(sbMock).entity();
        Mockito.doReturn(scMock).when(sbMock).create();

        Mockito.doReturn(expectedVmListAndCounter)
        .when(userVmDaoMock).searchAndCount(Mockito.any(), Mockito.any());
        Mockito.doReturn(expectedVmListAndCounter.first())
                .when(userVmDaoMock).listByIds(Mockito.anyList());
    }

    @Test
    public void searchForUserVmsInternalTestWithOnlyOneId() {
        preparesearchForUserVmsInternalTest();
        prepareSearchCriteriaWhenUseSetParameters();
        Mockito.doReturn(fakeVmId1).when(listVMsUsageHistoryCmdMock).getId();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getIds();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getName();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getKeyword();

        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Pair<List<UserVmVO>, Integer> result = spy.searchForUserVmsInternal(listVMsUsageHistoryCmdMock);

            Mockito.verify(scMock).setParameters(stringCaptor1.capture(), objectArrayCaptor.capture());
            Assert.assertEquals("idIN", stringCaptor1.getValue());
            Assert.assertEquals(fakeVmId1, objectArrayCaptor.getAllValues().get(0)[0]);
            Assert.assertEquals(expectedVmListAndCounter, result);
        }
    }

    @Test
    public void searchForUserVmsInternalTestWithAListOfIds() {
        List<Long> expected =  Arrays.asList(fakeVmId1, fakeVmId2);
        preparesearchForUserVmsInternalTest();
        prepareSearchCriteriaWhenUseSetParameters();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getId();
        Mockito.doReturn(expected).when(listVMsUsageHistoryCmdMock).getIds();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getName();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getKeyword();
        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Pair<List<UserVmVO>, Integer> result = spy.searchForUserVmsInternal(listVMsUsageHistoryCmdMock);

            Mockito.verify(scMock).setParameters(stringCaptor1.capture(), objectArrayCaptor.capture());
            Assert.assertEquals("idIN", stringCaptor1.getValue());
            Assert.assertArrayEquals(expected.toArray(), objectArrayCaptor.getAllValues().get(0));
            Assert.assertEquals(expectedVmListAndCounter, result);
        }
    }

    @Test
    public void searchForUserVmsInternalTestWithName() {
        preparesearchForUserVmsInternalTest();
        prepareSearchCriteriaWhenUseSetParameters();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getId();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getIds();
        Mockito.doReturn("fakeName").when(listVMsUsageHistoryCmdMock).getName();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getKeyword();

        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Pair<List<UserVmVO>, Integer> result = spy.searchForUserVmsInternal(listVMsUsageHistoryCmdMock);

            Mockito.verify(scMock).setParameters(stringCaptor1.capture(), objectArrayCaptor.capture());
            Assert.assertEquals("displayName", stringCaptor1.getValue());
            Assert.assertEquals("%fakeName%", objectArrayCaptor.getValue()[0]);
            Assert.assertEquals(expectedVmListAndCounter, result);
        }
    }

    @Test
    public void searchForUserVmsInternalTestWithKeyword() {
        preparesearchForUserVmsInternalTest();
        prepareSearchCriteriaWhenUseSetParameters();
        Mockito.doReturn(scMock).when(userVmDaoMock).createSearchCriteria();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getId();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getIds();
        Mockito.doReturn(null).when(listVMsUsageHistoryCmdMock).getName();
        Mockito.doReturn("fakeKeyword").when(listVMsUsageHistoryCmdMock).getKeyword();

        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Pair<List<UserVmVO>, Integer> result = spy.searchForUserVmsInternal(listVMsUsageHistoryCmdMock);

            Mockito.verify(scMock, Mockito.times(2)).addOr(stringCaptor1.capture(), opCaptor.capture(), objectArrayCaptor.capture());
            List<String> conditions = stringCaptor1.getAllValues();
            List<Object[]> params = objectArrayCaptor.getAllValues();
            Assert.assertEquals("displayName", conditions.get(0));
            Assert.assertEquals("state", conditions.get(1));
            Assert.assertEquals("%fakeKeyword%", params.get(0)[0]);
            Assert.assertEquals("fakeKeyword", params.get(1)[0]);
            Assert.assertEquals(expectedVmListAndCounter, result);
        }
    }

    @Test
    public void searchForVmMetricsStatsInternalTestWithAPopulatedListOfVms() {
        Mockito.doNothing().when(spy).validateDateParams(Mockito.any(), Mockito.any());
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(spy).findVmStatsAccordingToDateParams(
                Mockito.anyLong(), Mockito.any(), Mockito.any());
        Mockito.doReturn(fakeVmId1).when(userVmVOMock).getId();
        Map<Long,List<VmStatsVO>> expected = new HashMap<Long,List<VmStatsVO>>();
        expected.put(fakeVmId1, new ArrayList<VmStatsVO>());
        Date startDate = Mockito.mock(Date.class);
        Date endDate = Mockito.mock(Date.class);

        Map<Long,List<VmStatsVO>> result = spy.searchForVmMetricsStatsInternal(
                startDate, endDate, Arrays.asList(userVmVOMock));

        Mockito.verify(userVmVOMock).getId();
        Mockito.verify(spy).findVmStatsAccordingToDateParams(
                Mockito.anyLong(), Mockito.any(), Mockito.any());
        Assert.assertEquals(expected, result);
    }

    @Test
    public void searchForVmMetricsStatsInternalTestWithAnEmptyListOfVms() {
        Mockito.doNothing().when(spy).validateDateParams(Mockito.any(), Mockito.any());
        Map<Long,List<VmStatsVO>> expected = new HashMap<Long,List<VmStatsVO>>();
        Date startDate = Mockito.mock(Date.class);
        Date endDate = Mockito.mock(Date.class);
        Map<Long,List<VmStatsVO>> result = spy.searchForVmMetricsStatsInternal(
                startDate, endDate, new ArrayList<UserVmVO>());

        Mockito.verify(userVmVOMock, Mockito.never()).getId();
        Mockito.verify(spy, Mockito.never()).findVmStatsAccordingToDateParams(
                Mockito.anyLong(), Mockito.any(), Mockito.any());
        Assert.assertEquals(expected, result);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateDateParamsTestWithEndDateBeforeStartDate() {
        Date startDate = new Date();
        Date endDate = DateUtils.addSeconds(startDate, -1);

        spy.validateDateParams(startDate, endDate);
    }

    @Test
    public void findVmStatsAccordingToDateParamsTestWithStartDateAndEndDate() {
        Date startDate = new Date();
        Date endDate = DateUtils.addSeconds(startDate, 1);
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(vmStatsDaoMock).findByVmIdAndTimestampBetween(
                Mockito.anyLong(), Mockito.any(), Mockito.any());

        spy.findVmStatsAccordingToDateParams(fakeVmId1, startDate, endDate);

        Mockito.verify(vmStatsDaoMock).findByVmIdAndTimestampBetween(
              Mockito.anyLong(), Mockito.any(), Mockito.any());
    }

    @Test
    public void findVmStatsAccordingToDateParamsTestWithOnlyStartDate() {
        Date startDate = new Date();
        Date endDate = null;
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(vmStatsDaoMock).findByVmIdAndTimestampGreaterThanEqual(
                Mockito.anyLong(), Mockito.any());

        spy.findVmStatsAccordingToDateParams(fakeVmId1, startDate, endDate);

        Mockito.verify(vmStatsDaoMock).findByVmIdAndTimestampGreaterThanEqual(
              Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void findVmStatsAccordingToDateParamsTestWithOnlyEndDate() {
        Date startDate = null;
        Date endDate = new Date();
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(vmStatsDaoMock).findByVmIdAndTimestampLessThanEqual(
                Mockito.anyLong(), Mockito.any());

        spy.findVmStatsAccordingToDateParams(fakeVmId1, startDate, endDate);

        Mockito.verify(vmStatsDaoMock).findByVmIdAndTimestampLessThanEqual(
              Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void findVmStatsAccordingToDateParamsTestWithNoDate() {
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(vmStatsDaoMock).findByVmId(Mockito.anyLong());

        spy.findVmStatsAccordingToDateParams(fakeVmId1, null, null);

        Mockito.verify(vmStatsDaoMock).findByVmId(Mockito.anyLong());
    }

    @Test
    public void searchForHostMetricsStatsInternalTestWithAPopulatedListOfHosts() {
        Mockito.doReturn(new ArrayList<HostStatsVO>()).when(spy).findHostStatsAccordingToDateParams(
                Mockito.anyLong(), Mockito.any(), Mockito.any());
        Mockito.doReturn(1L).when(hostVOMock).getId();
        Map<Long, List<HostStatsVO>> expected = new HashMap<>();
        expected.put(1L, new ArrayList<>());

        Map<Long, List<HostStatsVO>> result = spy.searchForHostMetricsStatsInternal(null, null, Arrays.asList(hostVOMock));

        Mockito.verify(spy).findHostStatsAccordingToDateParams(1L, null, null);
        Assert.assertEquals(expected, result);
    }

    @Test
    public void searchForHostMetricsStatsInternalTestWithAnEmptyListOfHosts() {
        Map<Long, List<HostStatsVO>> result = spy.searchForHostMetricsStatsInternal(null, null, new ArrayList<>());

        Mockito.verify(spy, Mockito.never()).findHostStatsAccordingToDateParams(
                Mockito.anyLong(), Mockito.any(), Mockito.any());
        Assert.assertTrue(result.isEmpty());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void searchForHostMetricsStatsInternalTestWithEndDateBeforeStartDate() {
        Date startDate = new Date();

        spy.searchForHostMetricsStatsInternal(startDate, DateUtils.addSeconds(startDate, -1), Arrays.asList(hostVOMock));
    }

    @Test
    public void findHostStatsAccordingToDateParamsTestWithStartDateAndEndDate() {
        Date startDate = new Date();
        Date endDate = DateUtils.addSeconds(startDate, 1);

        spy.findHostStatsAccordingToDateParams(1L, startDate, endDate);

        Mockito.verify(hostStatsDaoMock).findByHostIdAndTimestampBetween(1L, startDate, endDate);
    }

    @Test
    public void findHostStatsAccordingToDateParamsTestWithOnlyStartDate() {
        Date startDate = new Date();

        spy.findHostStatsAccordingToDateParams(1L, startDate, null);

        Mockito.verify(hostStatsDaoMock).findByHostIdAndTimestampGreaterThanEqual(1L, startDate);
    }

    @Test
    public void findHostStatsAccordingToDateParamsTestWithOnlyEndDate() {
        Date endDate = new Date();

        spy.findHostStatsAccordingToDateParams(1L, null, endDate);

        Mockito.verify(hostStatsDaoMock).findByHostIdAndTimestampLessThanEqual(1L, endDate);
    }

    @Test
    public void findHostStatsAccordingToDateParamsTestWithNoDate() {
        spy.findHostStatsAccordingToDateParams(1L, null, null);

        Mockito.verify(hostStatsDaoMock).findByHostId(1L);
    }

    @Test
    public void createHostMetricsStatsResponseTestWithValidInput() {
        Mockito.doReturn(1L).when(hostVOMock).getId();
        Mockito.doReturn("host-uuid").when(hostVOMock).getUuid();
        Mockito.doReturn("host-name").when(hostVOMock).getName();
        Map<Long, List<HostStatsVO>> statsMap = new HashMap<>();
        statsMap.put(1L, new ArrayList<>());

        ListResponse<HostMetricsStatsResponse> result = spy.createHostMetricsStatsResponse(
                new Pair<>(Arrays.asList(hostVOMock), 5), statsMap);

        Assert.assertEquals(Integer.valueOf(5), result.getCount());
        Assert.assertEquals(1, result.getResponses().size());
    }

    @Test
    public void createHostStatsResponseTestMapsTheStoredValues() {
        Date timestamp = new Date();
        HostStatsEntryBase entry = new HostStatsEntryBase(1L, "host", 12.345, 0.5, 100.0, 200.0, 4096.0, 1024.0);
        HostStatsVO hostStatsVO = new HostStatsVO(1L, 2L, timestamp, new Gson().toJson(entry));

        List<StatsResponse> result = spy.createHostStatsResponse(Arrays.asList(hostStatsVO));

        Assert.assertEquals(1, result.size());
        JsonObject response = new Gson().toJsonTree(result.get(0)).getAsJsonObject();
        Assert.assertTrue(response.has("timestamp"));
        Assert.assertEquals("12.35%", response.get("cpuused").getAsString());
        Assert.assertEquals(100L, response.get("networkkbsread").getAsLong());
        Assert.assertEquals(200L, response.get("networkkbswrite").getAsLong());
        Assert.assertEquals(4096L, response.get("memorykbs").getAsLong());
        Assert.assertEquals(1024L, response.get("memoryintfreekbs").getAsLong());
    }

    @Test
    public void createVmMetricsStatsResponseTestWithValidInput() {
        Mockito.doReturn("").when(userVmVOMock).getUuid();
        Mockito.doReturn("").when(userVmVOMock).getName();
        Mockito.doReturn("").when(userVmVOMock).getDisplayName();
        Mockito.doReturn(fakeVmId1).when(userVmVOMock).getId();
        Mockito.doReturn(Arrays.asList(userVmVOMock)).when(expectedVmListAndCounterMock).first();
        Mockito.doReturn(null).when(vmStatsMapMock).get(Mockito.any());
        Mockito.doReturn(null).when(spy).createStatsResponse(Mockito.any());

        ListResponse<VmMetricsStatsResponse> result = spy.createVmMetricsStatsResponse(
                expectedVmListAndCounterMock.first(), vmStatsMapMock);

        Assert.assertEquals(Integer.valueOf(1), result.getCount());
    }

    @Test(expected = NullPointerException.class)
    public void createVmMetricsStatsResponseTestWithNoUserVmList() {
        spy.createVmMetricsStatsResponse(null, vmStatsMapMock);
    }

    @Test(expected = NullPointerException.class)
    public void createVmMetricsStatsResponseTestWithNoVmStatsList() {
        spy.createVmMetricsStatsResponse(expectedVmListAndCounterMock.first(), null);
    }

    @Test
    public void createStatsResponseTestWithValidStatsData() {
        final String fakeVmStatsData = "{\"vmId\":1,\"cpuUtilization\":15.615905273486222,\"networkReadKBs\":0.1,"
                + "\"networkWriteKBs\":0.2,\"diskReadIOs\":0.1,\"diskWriteIOs\":0.2,\"diskReadKBs\":1.1,"
                + "\"diskWriteKBs\":2.1,\"memoryKBs\":262144.0,\"intfreememoryKBs\":262144.0,\"targetmemoryKBs\":262144.0,"
                + "\"numCPUs\":1,\"entityType\":\"vm\"}";
        Mockito.doReturn(new Date()).when(vmStatsVOMock).getTimestamp();
        Mockito.doReturn(fakeVmStatsData).when(vmStatsVOMock).getVmStatsData();

        spy.createStatsResponse(Arrays.asList(vmStatsVOMock));
    }

    @Test
    public void searchForVolumesInternalWithValidParameters() {
        Mockito.doReturn(null).when(listVolumesUsageHistoryCmdMock).getId();
        Mockito.doReturn(Arrays.asList(1L, 2L)).when(listVolumesUsageHistoryCmdMock).getIds();
        Mockito.doReturn("volumeName").when(listVolumesUsageHistoryCmdMock).getName();
        Mockito.doReturn("keyword").when(listVolumesUsageHistoryCmdMock).getKeyword();
        Mockito.doReturn(volumeSearchBuilderMock).when(volumeDao).createSearchBuilder();
        Mockito.doReturn(volumeVOMock).when(volumeSearchBuilderMock).entity();
        SearchBuilder vmSearchBuilderMock = Mockito.mock(SearchBuilder.class);
        Mockito.doReturn(vmSearchBuilderMock).when(userVmDaoMock).createSearchBuilder();
        Mockito.doReturn(userVmVOMock).when(vmSearchBuilderMock).entity();
        Mockito.doReturn(volumeSearchCriteriaMock).when(volumeSearchBuilderMock).create();
        Mockito.doReturn(volumeSearchCriteriaMock).when(volumeDao).createSearchCriteria();
        Mockito.doReturn(new Pair<>(Arrays.asList(volumeVOMock), 1)).when(volumeDao).searchAndCount(Mockito.any(), Mockito.any());
        Mockito.doReturn(Arrays.asList(volumeVOMock)).when(volumeDao).listByIds(Mockito.anyList());


        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Pair<List<VolumeVO>, Integer> result = spy.searchForVolumesInternal(listVolumesUsageHistoryCmdMock);

            Assert.assertNotNull(result);
            Assert.assertEquals(1, result.second().intValue());
            Assert.assertEquals(volumeVOMock, result.first().get(0));
        }
    }

    @Test
    public void searchForVolumesInternalWithValidParametersNoItem() {
        Mockito.doReturn(1L).when(listVolumesUsageHistoryCmdMock).getId();
        Mockito.doReturn(volumeSearchBuilderMock).when(volumeDao).createSearchBuilder();
        Mockito.doReturn(volumeVOMock).when(volumeSearchBuilderMock).entity();
        Mockito.doReturn(volumeSearchCriteriaMock).when(volumeSearchBuilderMock).create();
        Mockito.doReturn(new Pair<>(Collections.emptyList(), 0)).when(volumeDao).searchAndCount(Mockito.any(), Mockito.any());


        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            CallContext callContextMock = Mockito.mock(CallContext.class);
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);
            Mockito.when(callContextMock.getCallingAccount()).thenReturn(mockAccount);
            Mockito.when(callContextMock.getCallingAccountId()).thenReturn(1L);
            Mockito.when(accountManager.isRootAdmin(1L)).thenReturn(true);
            Mockito.when(mockAccount.getType()).thenReturn(Account.Type.ADMIN);
            Pair<List<VolumeVO>, Integer> result = spy.searchForVolumesInternal(listVolumesUsageHistoryCmdMock);

            Assert.assertNotNull(result);
            Assert.assertEquals(0, result.second().intValue());
        }
    }

    private SearchCriteria<HostVO> prepareSearchForHostsInternal(Long id, List<Long> ids, String name, String keyword) {
        Mockito.doReturn(0L).when(listHostsUsageHistoryCmdMock).getStartIndex();
        Mockito.doReturn(20L).when(listHostsUsageHistoryCmdMock).getPageSizeVal();
        Mockito.doReturn(id).when(listHostsUsageHistoryCmdMock).getId();
        Mockito.doReturn(ids).when(listHostsUsageHistoryCmdMock).getIds();
        Mockito.doReturn(name).when(listHostsUsageHistoryCmdMock).getName();
        Mockito.doReturn(keyword).when(listHostsUsageHistoryCmdMock).getKeyword();
        SearchBuilder<HostVO> hostSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchCriteria<HostVO> hostSearchCriteria = Mockito.mock(SearchCriteria.class);
        Mockito.doReturn(hostSearchBuilder).when(hostDaoMock).createSearchBuilder();
        Mockito.doReturn(hostVOMock).when(hostSearchBuilder).entity();
        Mockito.doReturn(hostSearchCriteria).when(hostSearchBuilder).create();
        return hostSearchCriteria;
    }

    @Test
    public void searchForHostsInternalTestFiltersRoutingHostsByIdsNameAndKeyword() {
        SearchCriteria<HostVO> sc = prepareSearchForHostsInternal(null, Arrays.asList(1L, 2L), "kvm", "node");
        SearchCriteria<HostVO> keywordCriteria = Mockito.mock(SearchCriteria.class);
        Mockito.doReturn(keywordCriteria).when(hostDaoMock).createSearchCriteria();
        Pair<List<HostVO>, Integer> expected = new Pair<>(Arrays.asList(hostVOMock), 1);
        Mockito.doReturn(expected).when(hostDaoMock).searchAndCount(Mockito.eq(sc), Mockito.any());

        Pair<List<HostVO>, Integer> result = spy.searchForHostsInternal(listHostsUsageHistoryCmdMock);

        Assert.assertEquals(expected, result);
        Mockito.verify(sc).setParameters("type", Host.Type.Routing);
        Mockito.verify(sc).setParameters("idIN", 1L, 2L);
        Mockito.verify(sc).setParameters("name", "%kvm%");
        Mockito.verify(keywordCriteria).addOr("name", SearchCriteria.Op.LIKE, "%node%");
        Mockito.verify(sc).addAnd("name", SearchCriteria.Op.SC, keywordCriteria);
    }

    @Test
    public void searchForHostsInternalTestWithoutFiltersOnlyRestrictsToRoutingHosts() {
        SearchCriteria<HostVO> sc = prepareSearchForHostsInternal(null, null, null, null);
        Pair<List<HostVO>, Integer> expected = new Pair<>(new ArrayList<>(), 0);
        Mockito.doReturn(expected).when(hostDaoMock).searchAndCount(Mockito.eq(sc), Mockito.any());

        Pair<List<HostVO>, Integer> result = spy.searchForHostsInternal(listHostsUsageHistoryCmdMock);

        Assert.assertEquals(expected, result);
        Mockito.verify(sc).setParameters("type", Host.Type.Routing);
        Mockito.verify(sc, Mockito.never()).setParameters(Mockito.eq("idIN"), Mockito.any());
        Mockito.verify(sc, Mockito.never()).setParameters(Mockito.eq("name"), Mockito.any());
        Mockito.verify(hostDaoMock, Mockito.never()).createSearchCriteria();
    }

    @Test
    public void searchForHostMetricsStatsTestBuildsTheResponseFromTheHostsAndTheirStats() {
        Date startDate = new Date();
        Pair<List<HostVO>, Integer> hosts = new Pair<>(Arrays.asList(hostVOMock), 1);
        Map<Long, List<HostStatsVO>> stats = new HashMap<>();
        ListResponse<HostMetricsStatsResponse> expected = new ListResponse<>();
        Mockito.doReturn(startDate).when(listHostsUsageHistoryCmdMock).getStartDate();
        Mockito.doReturn(null).when(listHostsUsageHistoryCmdMock).getEndDate();
        Mockito.doReturn(hosts).when(spy).searchForHostsInternal(listHostsUsageHistoryCmdMock);
        Mockito.doReturn(stats).when(spy).searchForHostMetricsStatsInternal(startDate, null, hosts.first());
        Mockito.doReturn(expected).when(spy).createHostMetricsStatsResponse(hosts, stats);

        Assert.assertSame(expected, spy.searchForHostMetricsStats(listHostsUsageHistoryCmdMock));
    }

    @Test
    public void getCommandsTestRegistersListHostsUsageHistoryCmd() {
        Assert.assertTrue(spy.getCommands().contains(ListHostsUsageHistoryCmd.class));
    }
}
