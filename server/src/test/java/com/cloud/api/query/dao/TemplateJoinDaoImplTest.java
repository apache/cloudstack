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

import com.cloud.api.query.vo.TemplateJoinVO;
import com.cloud.cpu.CPU;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.storage.Storage;
import com.cloud.storage.VnfTemplateDetailVO;
import com.cloud.storage.VnfTemplateNicVO;
import com.cloud.storage.dao.VnfTemplateDetailsDao;
import com.cloud.storage.dao.VnfTemplateNicDao;
import com.cloud.template.TemplateManager;
import com.cloud.storage.dao.VMTemplatePoolDao;
import com.cloud.user.Account;
import com.cloud.user.AccountService;
import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.api.ResponseObject.ResponseView;
import org.apache.cloudstack.api.response.TemplateResponse;
import org.apache.cloudstack.api.response.VnfTemplateResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.storage.datastore.db.ImageStoreDao;
import org.apache.cloudstack.storage.datastore.db.ImageStoreVO;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.TemplateDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.TemplateDataStoreVO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class TemplateJoinDaoImplTest extends GenericDaoBaseWithTagInformationBaseTest<TemplateJoinVO, TemplateResponse> {

    @InjectMocks
    private TemplateJoinDaoImpl _templateJoinDaoImpl;

    @Mock
    private VnfTemplateNicDao vnfTemplateNicDao;

    @Mock
    private VnfTemplateDetailsDao vnfTemplateDetailsDao;

    @Mock
    private TemplateDataStoreDao templateDataStoreDao;

    @Mock
    private ImageStoreDao imageStoreDao;

    @Mock
    private PrimaryDataStoreDao primaryDataStoreDao;

    @Mock
    private VMTemplatePoolDao templatePoolDao;

    @Mock
    private AccountService accountService;

    @Mock
    private AnnotationDao annotationDao;

    private TemplateJoinVO template = new TemplateJoinVO();
    private TemplateResponse templateResponse = new TemplateResponse();

    //TemplateJoinVO fields
    private String uuid = "1234567890abc";
    private String name = TemplateManager.XS_TOOLS_ISO;
    private String displayText = "xen-pv-drv-iso";
    private boolean publicTemplate = true;
    private Date created = new Date();
    private Storage.ImageFormat format = Storage.ImageFormat.ISO;
    private String guestOSUuid = "987654321cba";
    private String guestOSName = "CentOS 4.5 (32-bit)";
    private boolean bootable = true;
    private Hypervisor.HypervisorType hypervisorType = Hypervisor.HypervisorType.XenServer;
    private boolean dynamicallyScalable = true;
    private Account.Type accountType = Account.Type.NORMAL;
    private String accountName = "system";
    private String domainUuid = "abcde1234567890";
    private String domainName = "ROOT";
    private String detailName = "detail_name1";
    private String detailValue = "detail_val";
    private Storage.TemplateType templateType = Storage.TemplateType.VNF;
    private Long templateId = 101L;

    @Before
    public void setup() {
        prepareSetup();
        populateTemplateJoinVO();
    }

    @Test
    public void testUpdateTemplateTagInfo() {
        testUpdateTagInformation(_templateJoinDaoImpl, template, templateResponse);
    }

    @Test
    public void testNewUpdateResponse() {
        final TemplateResponse response = _templateJoinDaoImpl.newUpdateResponse(template);
        Assert.assertEquals(uuid, response.getId());
        Assert.assertEquals(name, ReflectionTestUtils.getField(response, "name"));
        Assert.assertEquals(displayText, ReflectionTestUtils.getField(response, "displayText"));
        Assert.assertTrue((Boolean) ReflectionTestUtils.getField(response, "isPublic"));
        Assert.assertEquals(created, ReflectionTestUtils.getField(response, "created"));
        Assert.assertEquals(format, ReflectionTestUtils.getField(response, "format"));
        Assert.assertEquals(guestOSUuid, ReflectionTestUtils.getField(response, "osTypeId"));
        Assert.assertEquals(guestOSName, ReflectionTestUtils.getField(response, "osTypeName"));
        Assert.assertTrue((Boolean) ReflectionTestUtils.getField(response, "bootable"));
        Assert.assertEquals(hypervisorType, Hypervisor.HypervisorType.getType(ReflectionTestUtils.getField(response, "hypervisor").toString()));
        Assert.assertTrue((Boolean) ReflectionTestUtils.getField(response, "isDynamicallyScalable"));
        Assert.assertEquals(accountName, ReflectionTestUtils.getField(response, "account"));
        Assert.assertEquals(domainUuid, ReflectionTestUtils.getField(response, "domainId"));
        Assert.assertEquals(domainName, ReflectionTestUtils.getField(response, "domainName"));
        Assert.assertTrue(((Map) ReflectionTestUtils.getField(response, "details")).containsKey(detailName));
        Assert.assertEquals(detailValue, ((Map) ReflectionTestUtils.getField(response, "details")).get(detailName));
    }

    private void populateTemplateJoinVO() {
        ReflectionTestUtils.setField(template, "uuid", uuid);
        ReflectionTestUtils.setField(template, "name", name);
        ReflectionTestUtils.setField(template, "displayText", displayText);
        ReflectionTestUtils.setField(template, "publicTemplate", publicTemplate);
        ReflectionTestUtils.setField(template, "created", created);
        ReflectionTestUtils.setField(template, "format", format);
        ReflectionTestUtils.setField(template, "guestOSUuid", guestOSUuid);
        ReflectionTestUtils.setField(template, "guestOSName", guestOSName);
        ReflectionTestUtils.setField(template, "bootable", bootable);
        ReflectionTestUtils.setField(template, "hypervisorType", hypervisorType);
        ReflectionTestUtils.setField(template, "dynamicallyScalable", dynamicallyScalable);
        ReflectionTestUtils.setField(template, "accountType", accountType);
        ReflectionTestUtils.setField(template, "accountName", accountName);
        ReflectionTestUtils.setField(template, "domainUuid", domainUuid);
        ReflectionTestUtils.setField(template, "domainName", domainName);
        ReflectionTestUtils.setField(template, "detailName", detailName);
        ReflectionTestUtils.setField(template, "detailValue", detailValue);
        ReflectionTestUtils.setField(template, "templateType", templateType);
    }

    @Test
    public void testNewUpdateResponseForVnf() {
        ReflectionTestUtils.setField(template, "id", templateId);
        ReflectionTestUtils.setField(template, "templateType", templateType);

        VnfTemplateNicVO vnfNic1 = new VnfTemplateNicVO(templateId, 0L, "eth0", true, true, "first");
        VnfTemplateNicVO vnfNic2 = new VnfTemplateNicVO(templateId, 1L, "eth1", true, true, "second");
        Mockito.doReturn(Arrays.asList(vnfNic1, vnfNic2)).when(vnfTemplateNicDao).listByTemplateId(templateId);

        VnfTemplateDetailVO detail1 = new VnfTemplateDetailVO(templateId, "name1", "value1", true);
        VnfTemplateDetailVO detail2 = new VnfTemplateDetailVO(templateId, "name2", "value2", true);
        VnfTemplateDetailVO detail3 = new VnfTemplateDetailVO(templateId, "name3", "value3", true);
        Mockito.doReturn(Arrays.asList(detail1, detail2, detail3)).when(vnfTemplateDetailsDao).listDetails(templateId);

        final TemplateResponse response = _templateJoinDaoImpl.newUpdateResponse(template);
        Assert.assertTrue(response instanceof VnfTemplateResponse);
        Assert.assertEquals(2, ((VnfTemplateResponse)response).getVnfNics().size());
        Assert.assertEquals(3, ((VnfTemplateResponse)response).getVnfDetails().size());

    }

    private String buildWhere(TemplateListFilter filter, List<Object> params) {
        StringBuilder where = new StringBuilder();
        _templateJoinDaoImpl.appendCommonWhere(where, params, filter);
        return where.toString();
    }

    @Test
    public void testAppendCommonWhereTemplateType() {
        List<Object> params = new ArrayList<>();
        String where = buildWhere(TemplateListFilter.builder().templateType("SYSTEM").build(), params);
        Assert.assertTrue(where.contains(" AND vt.type = ?"));
        Assert.assertEquals(Arrays.<Object>asList("SYSTEM"), params);
    }

    @Test
    public void testAppendCommonWhereIsVnf() {
        Assert.assertTrue(buildWhere(TemplateListFilter.builder().isVnf(true).build(), new ArrayList<>()).contains("vt.type = 'VNF'"));
        Assert.assertTrue(buildWhere(TemplateListFilter.builder().isVnf(false).build(), new ArrayList<>()).contains("vt.type != 'VNF'"));
    }

    @Test
    public void testAppendCommonWhereForCks() {
        List<Object> params = new ArrayList<>();
        String where = buildWhere(TemplateListFilter.builder().forCks(true).build(), params);
        Assert.assertTrue(where.contains(" AND vt.for_cks = ?"));
        Assert.assertEquals(Arrays.<Object>asList(1), params);
    }

    @Test
    public void testAppendCommonWhereOnlyReadyIncludesExternalFormat() {
        String where = buildWhere(TemplateListFilter.builder().onlyReady(true).build(), new ArrayList<>());
        Assert.assertTrue(where.contains("vt.format IN ('BAREMETAL', 'EXTERNAL')"));
    }

    @Test
    public void testAppendCommonWhereOmitsUnsetTypeFilters() {
        String where = buildWhere(TemplateListFilter.builder().build(), new ArrayList<>());
        Assert.assertFalse(where.contains("for_cks"));
        Assert.assertFalse(where.contains("vt.type"));
    }

    @Test
    public void testAppendCommonWhereArchOsCategoryExtensionAndImageStore() {
        List<Object> params = new ArrayList<>();
        String where = buildWhere(TemplateListFilter.builder().arch(CPU.CPUArch.arm64)
                .guestOsIds(Arrays.asList(1L, 2L)).extensionId(5L).imageStoreId(7L).build(), params);
        Assert.assertTrue(where.contains(" AND vt.arch = ?"));
        Assert.assertTrue(where.contains(" AND vt.guest_os_id IN (?,?)"));
        Assert.assertTrue(where.contains(" AND vt.extension_id = ?"));
        Assert.assertTrue(where.contains(" AND tsr.store_id = ?"));
        Assert.assertEquals(Arrays.<Object>asList(CPU.CPUArch.arm64.getType(), 1L, 2L, 5L, 7L), params);
    }

    @Test
    public void testAppendCommonWhereDomainPathExactVsLike() {
        List<Object> params = new ArrayList<>();
        String exact = buildWhere(TemplateListFilter.builder().domainPathLike("/a/").domainPathExact(true).build(), params);
        Assert.assertTrue(exact.contains(" AND d.path = ?"));
        String like = buildWhere(TemplateListFilter.builder().domainPathLike("/a/%").build(), new ArrayList<>());
        Assert.assertTrue(like.contains(" AND d.path LIKE ?"));
    }

    @Test
    public void testListTemplatesInImageStoresSkipsStorelessEntry() {
        TemplateDataStoreVO storeless = new TemplateDataStoreVO(null, templateId);
        TemplateDataStoreVO inStore = new TemplateDataStoreVO(5L, templateId);
        Mockito.doReturn(Arrays.asList(storeless, inStore)).when(templateDataStoreDao).listByTemplateNotBypassed(templateId);

        List<TemplateDataStoreVO> result = _templateJoinDaoImpl.listTemplatesInImageStores(templateId);

        Assert.assertEquals(1, result.size());
        Assert.assertEquals(5L, result.get(0).getDataStoreId());
    }

    @Test
    public void testListTemplatesInImageStoresOnlyStorelessEntry() {
        TemplateDataStoreVO storeless = new TemplateDataStoreVO(null, templateId);
        Mockito.doReturn(List.of(storeless)).when(templateDataStoreDao).listByTemplateNotBypassed(templateId);

        Assert.assertTrue(_templateJoinDaoImpl.listTemplatesInImageStores(templateId).isEmpty());
    }

    @Test
    public void testNewIsoResponseWithStorelessEntry() {
        ReflectionTestUtils.setField(template, "id", templateId);
        ReflectionTestUtils.setField(template, "templateType", Storage.TemplateType.USER);
        TemplateDataStoreVO storeless = new TemplateDataStoreVO(null, templateId);
        TemplateDataStoreVO inStore = new TemplateDataStoreVO(5L, templateId);
        Mockito.doReturn(Arrays.asList(storeless, inStore)).when(templateDataStoreDao).listByTemplateNotBypassed(templateId);
        ImageStoreVO imageStore = Mockito.mock(ImageStoreVO.class);
        Mockito.doReturn("store5").when(imageStore).getName();
        Mockito.doReturn(imageStore).when(imageStoreDao).findById(5L);

        CallContext callContext = Mockito.mock(CallContext.class);
        Mockito.doReturn(Mockito.mock(Account.class)).when(callContext).getCallingAccount();
        try (MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            callContextMocked.when(CallContext::current).thenReturn(callContext);

            TemplateResponse response = _templateJoinDaoImpl.newIsoResponse(template, ResponseView.Restricted);

            List<Map<String, String>> downloadDetails = (List<Map<String, String>>) ReflectionTestUtils.getField(response, "downloadDetails");
            Assert.assertEquals(1, downloadDetails.size());
            Assert.assertEquals("store5", downloadDetails.get(0).get("datastore"));
        }
    }
}
