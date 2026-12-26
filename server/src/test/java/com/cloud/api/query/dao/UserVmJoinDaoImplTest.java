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
package com.cloud.api.query.dao;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.MockitoAnnotations.openMocks;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import com.cloud.storage.dao.VMTemplateDao;
import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ResponseObject;
import org.apache.cloudstack.api.response.NicResponse;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.extension.ExtensionHelper;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.storage.Storage;
import com.cloud.storage.VnfTemplateDetailVO;
import com.cloud.storage.VnfTemplateNicVO;
import com.cloud.storage.dao.VnfTemplateDetailsDao;
import com.cloud.storage.dao.VnfTemplateNicDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.UserStatisticsVO;
import com.cloud.user.dao.UserDao;
import com.cloud.user.dao.UserStatisticsDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.vm.dao.NicExtraDhcpOptionDao;
import com.cloud.vm.dao.NicNetworkMapDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VmIsoMapDao;

@RunWith(MockitoJUnitRunner.class)
public class UserVmJoinDaoImplTest extends GenericDaoBaseWithTagInformationBaseTest<UserVmJoinVO, UserVmResponse> {

    @InjectMocks
    private UserVmJoinDaoImpl _userVmJoinDaoImpl;

    @Mock
    private UserDao userDao;

    @Mock
    private AnnotationDao annotationDao;

    @Mock
    private AccountManager accountMgr;

    @Mock
    private VMInstanceDetailsDao _vmInstanceDetailsDao;

    @Mock
    private UserStatisticsDao userStatsDao;

    @Mock
    private VnfTemplateNicDao vnfTemplateNicDao;

    @Mock
    private VnfTemplateDetailsDao vnfTemplateDetailsDao;

    @Mock
    private VMTemplateDao vmTemplateDao;

    @Mock
    private VmIsoMapDao vmIsoMapDao;

    @Mock
    private HostDetailsDao hostDetailsDao;

    @Mock
    ExtensionHelper extensionHelper;

    @Mock
    NicExtraDhcpOptionDao nicExtraDhcpOptionDao;

    @Mock
    NicNetworkMapDao nicNetworkMapDao;

    private UserVmJoinVO userVm = new UserVmJoinVO();
    private UserVmResponse userVmResponse = new UserVmResponse();

    @Mock
    Account caller;

    @Mock
    UserVmJoinVO userVmMock;

    private Long vmId = 100L;

    private Long templateId = 101L;
    private AutoCloseable closeable;

    @Before
    public void setup() {
        closeable = openMocks(this);
        Mockito.lenient().when(vmIsoMapDao.listByVmId(anyLong())).thenReturn(Collections.emptyList());
        prepareSetup();
    }

    @Override
    @After
    public void tearDown() throws Exception {
        closeable.close();
        super.tearDown();
    }

    @Test
    public void testUpdateUserVmTagInfo(){
        testUpdateTagInformation(_userVmJoinDaoImpl, userVm, userVmResponse);
    }

    private void prepareNewUserVmResponseForVnfAppliance() {
        Mockito.when(userVmMock.getId()).thenReturn(vmId);
        Mockito.when(userVmMock.getTemplateId()).thenReturn(templateId);
        Mockito.when(userVmMock.getTemplateType()).thenReturn(Storage.TemplateType.VNF);
        Mockito.when(userVmMock.getTemplateFormat()).thenReturn(Storage.ImageFormat.OVA);

        Mockito.when(caller.getId()).thenReturn(2L);
        Mockito.when(accountMgr.isRootAdmin(nullable(Long.class))).thenReturn(true);

        SearchBuilder<UserStatisticsVO> searchBuilderMock = Mockito.mock(SearchBuilder.class);
        Mockito.doReturn(searchBuilderMock).when(userStatsDao).createSearchBuilder();
        UserStatisticsVO userStatisticsVOMock = Mockito.mock(UserStatisticsVO.class);
        Mockito.when(searchBuilderMock.entity()).thenReturn(userStatisticsVOMock);
        SearchCriteria<UserStatisticsVO> searchCriteriaMock = Mockito.mock(SearchCriteria.class);
        Mockito.doReturn(searchCriteriaMock).when(searchBuilderMock).create();
        Mockito.doReturn(Arrays.asList()).when(userStatsDao).search(searchCriteriaMock, null);

        VnfTemplateNicVO vnfNic1 = new VnfTemplateNicVO(templateId, 0L, "eth0", true, true, "first");
        VnfTemplateNicVO vnfNic2 = new VnfTemplateNicVO(templateId, 1L, "eth1", true, true, "second");
        Mockito.doReturn(Arrays.asList(vnfNic1, vnfNic2)).when(vnfTemplateNicDao).listByTemplateId(templateId);

        VnfTemplateDetailVO detail1 = new VnfTemplateDetailVO(templateId, "name1", "value1", true);
        VnfTemplateDetailVO detail2 = new VnfTemplateDetailVO(templateId, "name2", "value2", true);
        VnfTemplateDetailVO detail3 = new VnfTemplateDetailVO(templateId, "name3", "value3", true);
        Mockito.doReturn(Arrays.asList(detail1, detail2, detail3)).when(vnfTemplateDetailsDao).listDetails(templateId);
    }

    @Test
    public void testNewUserVmResponseForVnfAppliance() {
        prepareNewUserVmResponseForVnfAppliance();

        UserVmResponse response = _userVmJoinDaoImpl.newUserVmResponse(ResponseObject.ResponseView.Full, "virtualmachine", userVmMock,
                EnumSet.of(ApiConstants.VMDetails.all), null, null, caller);

        Assert.assertEquals(2, response.getVnfNics().size());
        Assert.assertEquals(3, response.getVnfDetails().size());
    }

    @Test
    public void testNewUserVmResponseForVnfApplianceVnfNics() {
        prepareNewUserVmResponseForVnfAppliance();

        UserVmResponse response = _userVmJoinDaoImpl.newUserVmResponse(ResponseObject.ResponseView.Full, "virtualmachine", userVmMock,
                EnumSet.of(ApiConstants.VMDetails.vnfnics), null, null, caller);

        Assert.assertEquals(2, response.getVnfNics().size());
        Assert.assertEquals(3, response.getVnfDetails().size());
    }

    @Test
    public void advertisedCdromCapReturnsDefaultWhenHostIdNull() {
        Assert.assertEquals(com.cloud.template.TemplateManager.DEFAULT_CDROM_MAX_PER_VM,
                _userVmJoinDaoImpl.advertisedCdromCap(null));
    }

    @Test
    public void advertisedCdromCapReturnsParsedValue() {
        com.cloud.host.DetailVO detail = Mockito.mock(com.cloud.host.DetailVO.class);
        Mockito.when(detail.getValue()).thenReturn("2");
        Mockito.when(hostDetailsDao.findDetail(7L, com.cloud.host.Host.HOST_CDROM_MAX_COUNT)).thenReturn(detail);
        Assert.assertEquals(2, _userVmJoinDaoImpl.advertisedCdromCap(7L));
    }

    @Test
    public void advertisedCdromCapFallsBackOnInvalidValue() {
        com.cloud.host.DetailVO detail = Mockito.mock(com.cloud.host.DetailVO.class);
        Mockito.when(detail.getValue()).thenReturn("xyz");
        Mockito.when(hostDetailsDao.findDetail(7L, com.cloud.host.Host.HOST_CDROM_MAX_COUNT)).thenReturn(detail);
        Assert.assertEquals(com.cloud.template.TemplateManager.DEFAULT_CDROM_MAX_PER_VM,
                _userVmJoinDaoImpl.advertisedCdromCap(7L));
    }

    @Test
    public void effectiveCdromMaxCountClampsToHypervisorCap() {
        UserVmJoinVO userVm = Mockito.mock(UserVmJoinVO.class);
        Mockito.when(userVm.getHostId()).thenReturn(7L);
        Mockito.when(userVm.getClusterId()).thenReturn(5L);
        com.cloud.host.DetailVO detail = Mockito.mock(com.cloud.host.DetailVO.class);
        Mockito.when(detail.getValue()).thenReturn("2");
        Mockito.when(hostDetailsDao.findDetail(7L, com.cloud.host.Host.HOST_CDROM_MAX_COUNT)).thenReturn(detail);
        // Configured cap defaults to 1 (no cluster override mocked); host advertises 2; clamps to 1.
        Assert.assertEquals(1, _userVmJoinDaoImpl.effectiveCdromMaxCount(userVm));
    }

    private UserVmJoinVO userVmWithNic(Integer nicNetworkRate) {
        UserVmJoinVO uvo = Mockito.mock(UserVmJoinVO.class);
        Mockito.when(uvo.getId()).thenReturn(vmId);
        Mockito.when(uvo.getNicId()).thenReturn(5L);
        Mockito.when(uvo.getNicNetworkRate()).thenReturn(nicNetworkRate);
        return uvo;
    }

    private NicResponse onlyNicOf(UserVmResponse response) {
        Assert.assertEquals(1, response.getNics().size());
        return response.getNics().iterator().next();
    }

    private NicResponse setUserVmResponseNic(Integer nicNetworkRate) {
        CallContext callContext = Mockito.mock(CallContext.class);
        Mockito.when(callContext.getCallingAccount()).thenReturn(caller);
        try (MockedStatic<CallContext> callContextStatic = Mockito.mockStatic(CallContext.class)) {
            callContextStatic.when(CallContext::current).thenReturn(callContext);
            UserVmResponse response = _userVmJoinDaoImpl.setUserVmResponse(ResponseObject.ResponseView.Full, new UserVmResponse(), userVmWithNic(nicNetworkRate));
            return onlyNicOf(response);
        }
    }

    @Test
    public void testSetUserVmResponseReportsNicNetworkRate() {
        Assert.assertEquals(Integer.valueOf(150), setUserVmResponseNic(150).getNetworkRate());
    }

    @Test
    public void testSetUserVmResponseReportsMissingZeroAndNegativeNicRateAsUnlimited() {
        Assert.assertEquals(Integer.valueOf(-1), setUserVmResponseNic(null).getNetworkRate());
        Assert.assertEquals(Integer.valueOf(-1), setUserVmResponseNic(0).getNetworkRate());
        Assert.assertEquals(Integer.valueOf(-1), setUserVmResponseNic(-1).getNetworkRate());
    }

    private NicResponse newUserVmResponseNic(Integer nicNetworkRate) {
        prepareNewUserVmResponseForVnfAppliance();
        Mockito.when(userVmMock.getNicId()).thenReturn(5L);
        Mockito.when(userVmMock.getNicNetworkRate()).thenReturn(nicNetworkRate);
        UserVmResponse response = _userVmJoinDaoImpl.newUserVmResponse(ResponseObject.ResponseView.Full, "virtualmachine", userVmMock,
                EnumSet.of(ApiConstants.VMDetails.all), null, null, caller);
        return onlyNicOf(response);
    }

    @Test
    public void testNewUserVmResponseReportsNicNetworkRate() {
        Assert.assertEquals(Integer.valueOf(150), newUserVmResponseNic(150).getNetworkRate());
    }

    @Test
    public void testNewUserVmResponseReportsMissingNicRateAsUnlimited() {
        Assert.assertEquals(Integer.valueOf(-1), newUserVmResponseNic(null).getNetworkRate());
    }

    private UserVmJoinVO mockVmRow(long id) {
        UserVmJoinVO row = Mockito.mock(UserVmJoinVO.class);
        Mockito.when(row.getId()).thenReturn(id);
        return row;
    }

    @Test
    public void testListOneRowPerVmReturnsSingleRowPerVmInIdOrder() {
        UserVmJoinDaoImpl dao = Mockito.spy(_userVmJoinDaoImpl);
        UserVmJoinVO vm1Disk1 = mockVmRow(1L);
        UserVmJoinVO vm1Disk2 = mockVmRow(1L);
        UserVmJoinVO vm2 = mockVmRow(2L);
        UserVmJoinVO vm3Nic1 = mockVmRow(3L);
        UserVmJoinVO vm3Nic2 = mockVmRow(3L);
        Mockito.doReturn(Arrays.asList(vm1Disk1, vm3Nic1, vm1Disk2, vm2, vm3Nic2)).when(dao).searchByIds(3L, 1L, 2L, 4L);

        List<UserVmJoinVO> result = dao.listOneRowPerVm(Arrays.asList(3L, 1L, 2L, 4L));

        Assert.assertEquals(Arrays.asList(vm3Nic1, vm1Disk1, vm2), result);
    }

    @Test
    public void testListOneRowPerVmEmptyIdsReturnsEmptyList() {
        UserVmJoinDaoImpl dao = Mockito.spy(_userVmJoinDaoImpl);

        Assert.assertTrue(dao.listOneRowPerVm(Collections.emptyList()).isEmpty());
        Mockito.verify(dao, Mockito.never()).searchByIds(Mockito.any());
    }
}
