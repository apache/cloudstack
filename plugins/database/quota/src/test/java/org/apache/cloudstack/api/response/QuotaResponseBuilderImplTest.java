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
package org.apache.cloudstack.api.response;

import java.math.BigDecimal;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Consumer;

import com.cloud.domain.Domain;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.user.AccountManager;
import com.cloud.user.UserVO;
import com.cloud.utils.Pair;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.api.InternalIdentity;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.command.QuotaBalanceCmd;
import org.apache.cloudstack.api.command.QuotaConfigureEmailCmd;
import org.apache.cloudstack.api.command.QuotaCreditsCmd;
import org.apache.cloudstack.api.command.QuotaCreditsListCmd;
import org.apache.cloudstack.api.command.QuotaEmailTemplateListCmd;
import org.apache.cloudstack.api.command.QuotaEmailTemplateUpdateCmd;
import org.apache.cloudstack.api.command.QuotaResourceStatementCmd;
import org.apache.cloudstack.api.command.QuotaSummaryCmd;
import org.apache.cloudstack.api.command.QuotaValidateActivationRuleCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.discovery.ApiDiscoveryService;
import org.apache.cloudstack.jsinterpreter.JsInterpreterHelper;
import org.apache.cloudstack.quota.QuotaManager;
import org.apache.cloudstack.quota.QuotaService;
import org.apache.cloudstack.quota.QuotaStatement;
import org.apache.cloudstack.quota.activationrule.presetvariables.PresetVariableDefinition;
import org.apache.cloudstack.quota.activationrule.presetvariables.PresetVariables;
import org.apache.cloudstack.quota.activationrule.presetvariables.Value;
import org.apache.cloudstack.quota.constant.QuotaConfig;
import org.apache.cloudstack.quota.constant.QuotaTypes;
import org.apache.cloudstack.quota.dao.QuotaAccountDao;
import org.apache.cloudstack.quota.dao.QuotaBalanceDao;
import org.apache.cloudstack.quota.dao.QuotaCreditsDao;
import org.apache.cloudstack.quota.dao.QuotaEmailConfigurationDao;
import org.apache.cloudstack.quota.dao.QuotaEmailTemplatesDao;
import org.apache.cloudstack.quota.dao.QuotaTariffDao;
import org.apache.cloudstack.quota.dao.QuotaUsageDao;
import org.apache.cloudstack.quota.dao.QuotaUsageJoinDao;
import org.apache.cloudstack.quota.vo.QuotaAccountVO;
import org.apache.cloudstack.quota.vo.QuotaBalanceVO;
import org.apache.cloudstack.quota.vo.QuotaCreditsVO;
import org.apache.cloudstack.quota.vo.QuotaEmailConfigurationVO;
import org.apache.cloudstack.quota.vo.QuotaEmailTemplatesVO;
import org.apache.cloudstack.quota.vo.QuotaTariffVO;
import org.apache.cloudstack.quota.vo.QuotaUsageJoinVO;
import org.apache.cloudstack.utils.jsinterpreter.JsInterpreter;

import org.apache.commons.lang3.time.DateUtils;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.UserDao;
import com.cloud.user.User;

import junit.framework.TestCase;


@RunWith(MockitoJUnitRunner.class)
public class QuotaResponseBuilderImplTest extends TestCase {

    @Mock
    QuotaTariffDao quotaTariffDaoMock;

    @Mock
    QuotaBalanceDao quotaBalanceDaoMock;

    @Mock
    QuotaCreditsDao quotaCreditsDaoMock;

    @Mock
    QuotaEmailTemplatesDao quotaEmailTemplateDaoMock;

    @Mock
    UserDao userDaoMock;

    @Mock
    User userMock;

    @Mock
    ApiDiscoveryService discoveryServiceMock;

    @Mock
    QuotaService quotaServiceMock;

    @Mock
    AccountDao accountDaoMock;

    @Mock
    Consumer<String> consumerStringMock;

    @Mock
    QuotaTariffVO quotaTariffVoMock;

    @Mock
    QuotaStatement quotaStatementMock;

    @Mock
    DomainDao domainDaoMock;

    @Mock
    QuotaUsageDao quotaUsageDaoMock;

    @Mock
    QuotaAccountDao quotaAccountDaoMock;

    @Mock
    QuotaEmailConfigurationDao quotaEmailConfigurationDaoMock;

    @Mock
    QuotaUsageJoinDao quotaUsageJoinDaoMock;

    @InjectMocks
    @Spy
    QuotaResponseBuilderImpl quotaResponseBuilderSpy;

    Date date = new Date();

    @Mock
    AccountVO accountMock;

    @Mock
    DomainVO domainVoMock;

    @Mock
    QuotaConfigureEmailCmd quotaConfigureEmailCmdMock;

    @Mock
    QuotaAccountVO quotaAccountVOMock;

    @Mock
    CallContext callContextMock;

    @Mock
    QuotaEmailTemplatesVO quotaEmailTemplatesVoMock;

    @Mock
    QuotaCreditsVO quotaCreditsVoMock;

    @Mock
    UserVO userVoMock;

    @Mock
    AccountManager accountManagerMock;

    @Mock
    Account callerAccountMock;

    @Mock
    User callerUserMock;

    @Mock
    EntityManager entityManagerMock;

    @Mock
    QuotaManager quotaManagerMock;

    @Mock
    QuotaBalanceVO quotaBalanceVoMock;

    @Before
    public void setup() {
        CallContext.register(callerUserMock, callerAccountMock);
    }

    @Mock
    Pair<List<QuotaSummaryResponse>, Integer> quotaSummaryResponseMock1, quotaSummaryResponseMock2;

    @Mock
    QuotaValidateActivationRuleCmd quotaValidateActivationRuleCmdMock = Mockito.mock(QuotaValidateActivationRuleCmd.class);

    @Mock
    JsInterpreterHelper jsInterpreterHelperMock = Mockito.mock(JsInterpreterHelper.class);

    private QuotaTariffVO makeTariffTestData() {
        QuotaTariffVO tariffVO = new QuotaTariffVO();
        tariffVO.setUsageType(QuotaTypes.IP_ADDRESS);
        tariffVO.setUsageName("ip address");
        tariffVO.setUsageUnit("IP-Month");
        tariffVO.setCurrencyValue(BigDecimal.valueOf(100.19));
        tariffVO.setEffectiveOn(new Date());
        tariffVO.setUsageDiscriminator("");
        return tariffVO;
    }

    @Test
    public void testQuotaResponse() {
        QuotaTariffVO tariffVO = makeTariffTestData();
        QuotaTariffResponse response = quotaResponseBuilderSpy.createQuotaTariffResponse(tariffVO, true);
        assertTrue(tariffVO.getUsageType() == response.getUsageType());
        assertTrue(tariffVO.getCurrencyValue().equals(response.getTariffValue()));
    }

    @Test
    public void createQuotaTariffResponseTestIfReturnsActivationRuleWithPermission() {
        QuotaTariffVO tariff = makeTariffTestData();
        tariff.setActivationRule("x === 10");

        QuotaTariffResponse tariffResponse = quotaResponseBuilderSpy.createQuotaTariffResponse(tariff, true);
        assertEquals("x === 10", tariffResponse.getActivationRule());
    }

    @Test
    public void createQuotaTariffResponseTestIfReturnsActivationRuleWithoutPermission() {
        QuotaTariffVO tariff = makeTariffTestData();
        tariff.setActivationRule("x === 10");

        QuotaTariffResponse tariffResponse = quotaResponseBuilderSpy.createQuotaTariffResponse(tariff, false);
        assertNull(tariffResponse.getActivationRule());
    }

    @Test
    public void testListQuotaEmailTemplates() {
        QuotaEmailTemplateListCmd cmd = new QuotaEmailTemplateListCmd();
        cmd.setTemplateName("some name");
        List<QuotaEmailTemplatesVO> templates = new ArrayList<>();
        QuotaEmailTemplatesVO template = new QuotaEmailTemplatesVO();
        template.setTemplateName("template");
        templates.add(template);
        Mockito.when(quotaEmailTemplateDaoMock.listAllQuotaEmailTemplates(Mockito.anyString())).thenReturn(templates);

        Assert.assertEquals(1, quotaResponseBuilderSpy.listQuotaEmailTemplates(cmd).size());
    }

    @Test
    public void testUpdateQuotaEmailTemplate() {
        QuotaEmailTemplateUpdateCmd cmd = new QuotaEmailTemplateUpdateCmd();
        cmd.setTemplateBody("some body");
        cmd.setTemplateName("some name");
        cmd.setTemplateSubject("some subject");

        List<QuotaEmailTemplatesVO> templates = new ArrayList<>();

        Mockito.when(quotaEmailTemplateDaoMock.listAllQuotaEmailTemplates(Mockito.anyString())).thenReturn(templates);
        Mockito.when(quotaEmailTemplateDaoMock.updateQuotaEmailTemplate(Mockito.any(QuotaEmailTemplatesVO.class))).thenReturn(true);

        // invalid template test
        assertFalse(quotaResponseBuilderSpy.updateQuotaEmailTemplate(cmd));

        // valid template test
        QuotaEmailTemplatesVO template = new QuotaEmailTemplatesVO();
        template.setTemplateName("template");
        templates.add(template);
        assertTrue(quotaResponseBuilderSpy.updateQuotaEmailTemplate(cmd));
    }

    @Test
    public void testStartOfNextDayWithoutParameters() {
        Date nextDate = quotaResponseBuilderSpy.startOfNextDay();

        LocalDateTime tomorrowAtStartOfTheDay = LocalDate.now().atStartOfDay().plusDays(1);
        Date expectedNextDate = Date.from(tomorrowAtStartOfTheDay.atZone(ZoneId.systemDefault()).toInstant());

        Assert.assertEquals(expectedNextDate, nextDate);
    }

    @Test
    public void testStartOfNextDayWithParameter() {
        Date anyDate = new Date(1242421545757532l);

        Date nextDayDate = quotaResponseBuilderSpy.startOfNextDay(anyDate);

        LocalDateTime nextDayLocalDateTimeAtStartOfTheDay = anyDate.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1).atStartOfDay();
        Date expectedNextDate = Date.from(nextDayLocalDateTimeAtStartOfTheDay.atZone(ZoneId.systemDefault()).toInstant());

        Assert.assertEquals(expectedNextDate, nextDayDate);
    }

    @Test
    public void validateStringsOnCreatingNewQuotaTariffTestNullValueDoNothing() {
        quotaResponseBuilderSpy.validateStringsOnCreatingNewQuotaTariff(consumerStringMock, null);
        Mockito.verify(consumerStringMock, Mockito.never()).accept(Mockito.anyString());
    }

    @Test
    public void validateStringsOnCreatingNewQuotaTariffTestEmptyValueCallMethodWithNull() {
        quotaResponseBuilderSpy.validateStringsOnCreatingNewQuotaTariff(consumerStringMock, "");
        Mockito.verify(consumerStringMock).accept(null);
    }

    @Test
    public void validateStringsOnCreatingNewQuotaTariffTestValueCallMethodWithValue() {
        String value = "test";
        quotaResponseBuilderSpy.validateStringsOnCreatingNewQuotaTariff(consumerStringMock, value);
        Mockito.verify(consumerStringMock).accept(value);
    }

    @Test
    public void validateValueOnCreatingNewQuotaTariffTestNullValueDoNothing() {
        quotaResponseBuilderSpy.validateValueOnCreatingNewQuotaTariff(quotaTariffVoMock, null);
        Mockito.verify(quotaTariffVoMock, Mockito.never()).setCurrencyValue(Mockito.any(BigDecimal.class));
    }

    @Test
    public void validateValueOnCreatingNewQuotaTariffTestAnyValueIsSet() {
        Double value = 0.0;
        quotaResponseBuilderSpy.validateValueOnCreatingNewQuotaTariff(quotaTariffVoMock, value);
        Mockito.verify(quotaTariffVoMock).setCurrencyValue(BigDecimal.valueOf(value));
    }

    @Test
    public void validateEndDateOnCreatingNewQuotaTariffTestNullEndDateDoNothing() {
        Date startDate = null;
        Date endDate = null;

        quotaResponseBuilderSpy.validateEndDateOnCreatingNewQuotaTariff(quotaTariffVoMock, startDate, endDate);
        Mockito.verify(quotaTariffVoMock, Mockito.never()).setEndDate(Mockito.any(Date.class));
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateEndDateOnCreatingNewQuotaTariffTestEndDateLessThanStartDateThrowInvalidParameterValueException() {
        Date startDate = date;
        Date endDate = DateUtils.addSeconds(startDate, -1);

        quotaResponseBuilderSpy.validateEndDateOnCreatingNewQuotaTariff(quotaTariffVoMock, startDate, endDate);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateEndDateOnCreatingNewQuotaTariffTestEndDateLessThanNowThrowInvalidParameterValueException() {
        Date startDate = DateUtils.addDays(date, -100);
        Date endDate = DateUtils.addDays(new Date(), -1);

        quotaResponseBuilderSpy.validateEndDateOnCreatingNewQuotaTariff(quotaTariffVoMock, startDate, endDate);
    }

    @Test
    public void validateEndDateOnCreatingNewQuotaTariffTestSetValidEndDate() {
        Date startDate = DateUtils.addDays(date, -100);
        Date endDate = DateUtils.addMinutes(new Date(), 1);

        quotaResponseBuilderSpy.validateEndDateOnCreatingNewQuotaTariff(quotaTariffVoMock, startDate, endDate);
        Mockito.verify(quotaTariffVoMock).setEndDate(Mockito.any(Date.class));
    }

    @Test
    public void getNewQuotaTariffObjectTestCreateFromCurrentQuotaTariff() throws Exception {
        try (MockedConstruction<QuotaTariffVO> quotaTariffVOMockedConstruction = Mockito.mockConstruction(QuotaTariffVO.class, (mock,
                                                                                                        context) -> {
        })) {
            QuotaTariffVO result = quotaResponseBuilderSpy.getNewQuotaTariffObject(quotaTariffVoMock, "", 0);
            Assert.assertEquals(quotaTariffVOMockedConstruction.constructed().get(0), result);
        }
    }

    @Test (expected = InvalidParameterValueException.class)
    public void getNewQuotaTariffObjectTestSetInvalidUsageTypeThrowsInvalidParameterValueException() throws InvalidParameterValueException {
        quotaResponseBuilderSpy.getNewQuotaTariffObject(null, "test", 0);
    }

    @Test
    public void getNewQuotaTariffObjectTestReturnValidObject() throws InvalidParameterValueException {
        String name = "test";
        int usageType = 1;
        QuotaTariffVO result = quotaResponseBuilderSpy.getNewQuotaTariffObject(null, name, usageType);

        Assert.assertEquals(name, result.getName());
        Assert.assertEquals(usageType, result.getUsageType());
    }

    @Test
    public void persistNewQuotaTariffTestpersistNewQuotaTariff() {
        Mockito.doReturn(quotaTariffVoMock).when(quotaResponseBuilderSpy).getNewQuotaTariffObject(Mockito.any(QuotaTariffVO.class), Mockito.anyString(), Mockito.anyInt());
        Mockito.doNothing().when(quotaResponseBuilderSpy).validateEndDateOnCreatingNewQuotaTariff(Mockito.any(QuotaTariffVO.class), Mockito.any(Date.class), Mockito.any(Date.class));
        Mockito.doNothing().when(quotaResponseBuilderSpy).validateValueOnCreatingNewQuotaTariff(Mockito.any(QuotaTariffVO.class), Mockito.anyDouble());
        Mockito.doNothing().when(quotaResponseBuilderSpy).validateStringsOnCreatingNewQuotaTariff(Mockito.any(Consumer.class), Mockito.anyString());
        Mockito.doReturn(quotaTariffVoMock).when(quotaTariffDaoMock).addQuotaTariff(Mockito.any(QuotaTariffVO.class));
        Mockito.doNothing().when(quotaResponseBuilderSpy).validatePositionOnCreatingNewQuotaTariff(Mockito.any(QuotaTariffVO.class), Mockito.anyInt());


        quotaResponseBuilderSpy.persistNewQuotaTariff(quotaTariffVoMock, "", 1, date, 1l, date, 1.0, "", "", 2);

        Mockito.verify(quotaTariffDaoMock).addQuotaTariff(Mockito.any(QuotaTariffVO.class));
    }

    @Test (expected = ServerApiException.class)
    public void deleteQuotaTariffTestQuotaDoesNotExistThrowsServerApiException() {
        quotaResponseBuilderSpy.deleteQuotaTariff("");
    }

    @Test
    public void deleteQuotaTariffTestUpdateRemoved() {
        Mockito.doReturn(quotaTariffVoMock).when(quotaTariffDaoMock).findByUuid(Mockito.anyString());
        Mockito.doReturn(true).when(quotaTariffDaoMock).updateQuotaTariff(Mockito.any(QuotaTariffVO.class));

        Assert.assertTrue(quotaResponseBuilderSpy.deleteQuotaTariff(""));

        Mockito.verify(quotaTariffVoMock).setRemoved(Mockito.any(Date.class));
    }

    @Test
    public void filterSupportedTypesTestReturnWhenQuotaTypeDoesNotMatch() throws NoSuchFieldException {
        List<Pair<String, String>> variables = new ArrayList<>();
        Class<?> clazz = Value.class;
        PresetVariableDefinition presetVariableDefinitionAnnotation = clazz.getDeclaredField("host").getAnnotation(PresetVariableDefinition.class);
        QuotaTypes quotaType = QuotaTypes.getQuotaType(QuotaTypes.NETWORK_OFFERING);
        int expectedVariablesSize = 0;

        quotaResponseBuilderSpy.filterSupportedTypes(variables, quotaType, presetVariableDefinitionAnnotation, clazz, null);

        assertEquals(expectedVariablesSize, variables.size());
    }

    @Test
    public void filterSupportedTypesTestAddPresetVariableWhenClassIsNotInstanceOfGenericPresetVariableAndComputingResource() throws NoSuchFieldException {
        List<Pair<String, String>> variables = new ArrayList<>();
        Class<?> clazz = PresetVariables.class;
        PresetVariableDefinition presetVariableDefinitionAnnotation = clazz.getDeclaredField("resourceType").getAnnotation(PresetVariableDefinition.class);
        QuotaTypes quotaType = QuotaTypes.getQuotaType(QuotaTypes.NETWORK_OFFERING);
        int expectedVariablesSize = 1;
        String expectedVariableName = "variable.name";

        quotaResponseBuilderSpy.filterSupportedTypes(variables, quotaType, presetVariableDefinitionAnnotation, clazz, "variable.name");

        assertEquals(expectedVariablesSize, variables.size());
        assertEquals(expectedVariableName, variables.get(0).first());
    }

    @Test
    public void filterSupportedTypesTestCallRecursiveMethodWhenIsGenericPresetVariableClassOrComputingResourceClass() throws NoSuchFieldException {
        List<Pair<String, String>> variables = new ArrayList<>();
        Class<?> clazz = Value.class;
        PresetVariableDefinition presetVariableDefinitionAnnotation = clazz.getDeclaredField("storage").getAnnotation(PresetVariableDefinition.class);
        QuotaTypes quotaType = QuotaTypes.getQuotaType(QuotaTypes.VOLUME);

        quotaResponseBuilderSpy.filterSupportedTypes(variables, quotaType, presetVariableDefinitionAnnotation, clazz, "variable.name");

        Mockito.verify(quotaResponseBuilderSpy, Mockito.atLeastOnce()).addAllPresetVariables(Mockito.any(), Mockito.any(QuotaTypes.class), Mockito.anyList(),
                Mockito.anyString());
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateQuotaConfigureEmailCmdParametersTestNullQuotaAccount() {
        Mockito.doReturn(null).when(quotaAccountDaoMock).findByIdQuotaAccount(Mockito.any());
        quotaResponseBuilderSpy.validateQuotaConfigureEmailCmdParameters(quotaConfigureEmailCmdMock);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateQuotaConfigureEmailCmdParametersTestNullTemplateNameAndMinBalance() {
        Mockito.doReturn(quotaAccountVOMock).when(quotaAccountDaoMock).findByIdQuotaAccount(Mockito.any());
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getTemplateName();
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getMinBalance();
        quotaResponseBuilderSpy.validateQuotaConfigureEmailCmdParameters(quotaConfigureEmailCmdMock);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateQuotaConfigureEmailCmdParametersTestEnableNullAndTemplateNameNotNull() {
        Mockito.doReturn(quotaAccountVOMock).when(quotaAccountDaoMock).findByIdQuotaAccount(Mockito.any());
        Mockito.doReturn(QuotaConfig.QuotaEmailTemplateTypes.QUOTA_LOW.toString()).when(quotaConfigureEmailCmdMock).getTemplateName();
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getEnable();
        quotaResponseBuilderSpy.validateQuotaConfigureEmailCmdParameters(quotaConfigureEmailCmdMock);
    }

    @Test
    public void validateQuotaConfigureEmailCmdParametersTestNullTemplateName() {
        Mockito.doReturn(quotaAccountVOMock).when(quotaAccountDaoMock).findByIdQuotaAccount(Mockito.any());
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getTemplateName();
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getEnable();
        Mockito.doReturn(100D).when(quotaConfigureEmailCmdMock).getMinBalance();
        quotaResponseBuilderSpy.validateQuotaConfigureEmailCmdParameters(quotaConfigureEmailCmdMock);
    }

    @Test
    public void validateQuotaConfigureEmailCmdParametersTestWithTemplateNameAndEnable() {
        Mockito.doReturn(quotaAccountVOMock).when(quotaAccountDaoMock).findByIdQuotaAccount(Mockito.any());
        Mockito.doReturn(QuotaConfig.QuotaEmailTemplateTypes.QUOTA_LOW.toString()).when(quotaConfigureEmailCmdMock).getTemplateName();
        Mockito.doReturn(true).when(quotaConfigureEmailCmdMock).getEnable();
        quotaResponseBuilderSpy.validateQuotaConfigureEmailCmdParameters(quotaConfigureEmailCmdMock);
    }

    @Test
    public void createQuotaSummaryResponseTestNotListAllAndAllAccountTypesReturnsSingleRecord() {
        QuotaSummaryCmd cmd = new QuotaSummaryCmd();

        try(MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            callContextMocked.when(CallContext::current).thenReturn(callContextMock);

            Mockito.doReturn(accountMock).when(callContextMock).getCallingAccount();

            Mockito.doReturn(quotaSummaryResponseMock1).when(quotaResponseBuilderSpy).getQuotaSummaryResponse(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

            for (Account.Type type : Account.Type.values()) {
                Mockito.doReturn(type).when(accountMock).getType();

                Pair<List<QuotaSummaryResponse>, Integer> result = quotaResponseBuilderSpy.createQuotaSummaryResponse(cmd);
                Assert.assertEquals(quotaSummaryResponseMock1, result);
            }

            Mockito.verify(quotaResponseBuilderSpy, Mockito.times(Account.Type.values().length)).getQuotaSummaryResponse(Mockito.any(), Mockito.any(), Mockito.any(),
                    Mockito.any());
        };
    }

    @Test
    public void getDomainPathByDomainIdForDomainAdminTestAccountNotDomainAdminReturnsNull() {
        for (Account.Type type : Account.Type.values()) {
            if (Account.Type.DOMAIN_ADMIN.equals(type)) {
                continue;
            }

            Mockito.doReturn(type).when(accountMock).getType();
            Assert.assertNull(quotaResponseBuilderSpy.getDomainPathByDomainIdForDomainAdmin(accountMock));
        }
    }

    @Test(expected = InvalidParameterValueException.class)
    public void getDomainPathByDomainIdForDomainAdminTestDomainFromCallerIsNullThrowsInvalidParameterValueException() {
        Mockito.doReturn(Account.Type.DOMAIN_ADMIN).when(accountMock).getType();
        Mockito.doReturn(null).when(domainDaoMock).findById(Mockito.anyLong());
        Mockito.lenient().doNothing().when(accountManagerMock).checkAccess(Mockito.any(Account.class), Mockito.any(Domain.class));

        quotaResponseBuilderSpy.getDomainPathByDomainIdForDomainAdmin(accountMock);
    }

    @Test
    public void getDomainPathByDomainIdForDomainAdminTestDomainFromCallerIsNotNullReturnsPath() {
        String expected = "/test/";

        Mockito.doReturn(Account.Type.DOMAIN_ADMIN).when(accountMock).getType();
        Mockito.doReturn(domainVoMock).when(domainDaoMock).findById(Mockito.anyLong());
        Mockito.doNothing().when(accountManagerMock).checkAccess(Mockito.any(Account.class), Mockito.any(Domain.class));
        Mockito.doReturn(expected).when(domainVoMock).getPath();

        String result = quotaResponseBuilderSpy.getDomainPathByDomainIdForDomainAdmin(accountMock);
        Assert.assertEquals(expected, result);
    }

    @Test
    public void getQuotaEmailConfigurationVoTestTemplateNameIsNull() {
        Mockito.doReturn(null).when(quotaConfigureEmailCmdMock).getTemplateName();

        QuotaEmailConfigurationVO result = quotaResponseBuilderSpy.getQuotaEmailConfigurationVo(quotaConfigureEmailCmdMock);

        Assert.assertNull(result);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void getQuotaEmailConfigurationVoTestNoTemplateFound() {
        Mockito.doReturn("name").when(quotaConfigureEmailCmdMock).getTemplateName();
        Mockito.doReturn(new ArrayList<QuotaEmailTemplatesVO>()).when(quotaEmailTemplateDaoMock).listAllQuotaEmailTemplates(Mockito.any());

        quotaResponseBuilderSpy.getQuotaEmailConfigurationVo(quotaConfigureEmailCmdMock);
    }

    @Test
    public void getQuotaEmailConfigurationVoTestNewConfiguration() {
        Mockito.doReturn("name").when(quotaConfigureEmailCmdMock).getTemplateName();
        List<QuotaEmailTemplatesVO> templatesVOArrayList = List.of(quotaEmailTemplatesVoMock);
        Mockito.doReturn(templatesVOArrayList).when(quotaEmailTemplateDaoMock).listAllQuotaEmailTemplates(Mockito.any());
        Mockito.doReturn(null).when(quotaEmailConfigurationDaoMock).findByAccountIdAndEmailTemplateId(Mockito.anyLong(), Mockito.anyLong());

        QuotaEmailConfigurationVO result = quotaResponseBuilderSpy.getQuotaEmailConfigurationVo(quotaConfigureEmailCmdMock);

        Mockito.verify(quotaEmailConfigurationDaoMock).persistQuotaEmailConfiguration(Mockito.any());
        assertEquals(0, result.getAccountId());
        assertEquals(0, result.getEmailTemplateId());
        assertFalse(result.isEnabled());
    }

    @Test
    public void getQuotaEmailConfigurationVoTestExistingConfiguration() {
        Mockito.doReturn("name").when(quotaConfigureEmailCmdMock).getTemplateName();
        List<QuotaEmailTemplatesVO> templatesVOArrayList = List.of(quotaEmailTemplatesVoMock);
        Mockito.doReturn(templatesVOArrayList).when(quotaEmailTemplateDaoMock).listAllQuotaEmailTemplates(Mockito.any());

        QuotaEmailConfigurationVO quotaEmailConfigurationVO = new QuotaEmailConfigurationVO(1, 2, true);
        Mockito.doReturn(quotaEmailConfigurationVO).when(quotaEmailConfigurationDaoMock).findByAccountIdAndEmailTemplateId(Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(quotaEmailConfigurationVO).when(quotaEmailConfigurationDaoMock).updateQuotaEmailConfiguration(Mockito.any());

        QuotaEmailConfigurationVO result = quotaResponseBuilderSpy.getQuotaEmailConfigurationVo(quotaConfigureEmailCmdMock);

        Mockito.verify(quotaEmailConfigurationDaoMock).updateQuotaEmailConfiguration(Mockito.any());

        assertEquals(1, result.getAccountId());
        assertEquals(2, result.getEmailTemplateId());
        assertFalse(result.isEnabled());
    }

    @Test
    public void validatePositionOnCreatingNewQuotaTariffTestNullValueDoNothing() {
        quotaResponseBuilderSpy.validatePositionOnCreatingNewQuotaTariff(quotaTariffVoMock, null);
        Mockito.verify(quotaTariffVoMock, Mockito.never()).setPosition(Mockito.any());
    }

    @Test
    public void validatePositionOnCreatingNewQuotaTariffTestAnyValueIsSet() {
        Integer position = 1;
        quotaResponseBuilderSpy.validatePositionOnCreatingNewQuotaTariff(quotaTariffVoMock, position);
        Mockito.verify(quotaTariffVoMock).setPosition(position);
    }


    @Test
    public void isUserAllowedToSeeActivationRulesTestWithPermissionToCreateTariff() {
        ApiDiscoveryResponse response = new ApiDiscoveryResponse();
        response.setName("quotaTariffCreate");

        List<ApiDiscoveryResponse> cmdList = new ArrayList<>();
        cmdList.add(response);

        ListResponse<ApiDiscoveryResponse> responseList = new ListResponse<>();
        responseList.setResponses(cmdList);

        Mockito.doReturn(responseList).when(discoveryServiceMock).listApis(userMock, null, null);

        assertTrue(quotaResponseBuilderSpy.isUserAllowedToSeeActivationRules(userMock));
    }

    @Test
    public void isUserAllowedToSeeActivationRulesTestWithPermissionToUpdateTariff() {
        ApiDiscoveryResponse response = new ApiDiscoveryResponse();
        response.setName("quotaTariffUpdate");

        List<ApiDiscoveryResponse> cmdList = new ArrayList<>();
        cmdList.add(response);

        ListResponse<ApiDiscoveryResponse> responseList = new ListResponse<>();
        responseList.setResponses(cmdList);

        Mockito.doReturn(responseList).when(discoveryServiceMock).listApis(userMock, null, null);

        assertTrue(quotaResponseBuilderSpy.isUserAllowedToSeeActivationRules(userMock));
    }

    @Test
    public void isUserAllowedToSeeActivationRulesTestWithNoPermission() {
        ApiDiscoveryResponse response = new ApiDiscoveryResponse();
        response.setName("testCmd");

        List<ApiDiscoveryResponse> cmdList = new ArrayList<>();
        cmdList.add(response);

        ListResponse<ApiDiscoveryResponse> responseList = new ListResponse<>();
        responseList.setResponses(cmdList);

        Mockito.doReturn(responseList).when(discoveryServiceMock).listApis(userMock, null, null);

        assertFalse(quotaResponseBuilderSpy.isUserAllowedToSeeActivationRules(userMock));
    }

    @Test
    public void createQuotaCreditsListResponseTestReturnsObject() {
        List<QuotaCreditsVO> credits = new ArrayList<>();
        credits.add(new QuotaCreditsVO());
        QuotaCreditsResponse expectedQuotaCreditsResponse = new QuotaCreditsResponse();

        Mockito.doReturn(credits).when(quotaResponseBuilderSpy).getCreditsForQuotaCreditsList(Mockito.any());
        Mockito.doReturn(userVoMock).when(quotaResponseBuilderSpy).getCreditorForQuotaCreditsList(Mockito.any(), Mockito.any());
        Mockito.doReturn(expectedQuotaCreditsResponse).when(quotaResponseBuilderSpy).createQuotaCreditsResponse(credits.get(0), userVoMock);

        Pair<List<QuotaCreditsResponse>, Integer> result = quotaResponseBuilderSpy.createQuotaCreditsListResponse(createQuotaCreditsListCmdForTests());

        Assert.assertEquals(expectedQuotaCreditsResponse, result.first().get(0));
        Assert.assertEquals(1, (int) result.second());
    }

    private QuotaCreditsListCmd createQuotaCreditsListCmdForTests() {
        QuotaCreditsListCmd cmd = Mockito.mock(QuotaCreditsListCmd.class);
        Mockito.doReturn(1L).when(cmd).getEntityOwnerId();
        Mockito.doReturn(2L).when(cmd).getDomainId();
        Mockito.doReturn(new Date()).when(cmd).getStartDate();
        Mockito.doReturn(new Date()).when(cmd).getEndDate();
        return cmd;
    }

    @Test(expected = InvalidParameterValueException.class)
    public void getCreditsForQuotaCreditsListTestThrowsInvalidParameterValueExceptionWhenStartDateIsAfterEndDate() {
        QuotaCreditsListCmd cmd = createQuotaCreditsListCmdForTests();
        Mockito.doReturn(DateUtils.addDays(new Date(), -1)).when(cmd).getEndDate();

        quotaResponseBuilderSpy.getCreditsForQuotaCreditsList(cmd);
    }

    @Test
    public void getCreditsForQuotaCreditsListTestReturnsData() {
        QuotaCreditsListCmd cmd = createQuotaCreditsListCmdForTests();
        List<QuotaCreditsVO> expected = new ArrayList<>();
        expected.add(new QuotaCreditsVO());

        Mockito.doReturn(expected).when(quotaCreditsDaoMock).findCredits(Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any());

        List<QuotaCreditsVO> result = quotaResponseBuilderSpy.getCreditsForQuotaCreditsList(cmd);

        Assert.assertEquals(expected, result);
    }

    @Test
    public void getCreditorForQuotaCreditsListTestReturnsUserFromMapWhenMapHasCreditor() {
        Long creditorId = 1L;
        Map<Long, UserVO> userMap = new HashMap<>();

        userMap.put(creditorId, userVoMock);
        Mockito.doReturn(creditorId).when(quotaCreditsVoMock).getUpdatedBy();

        UserVO result = quotaResponseBuilderSpy.getCreditorForQuotaCreditsList(quotaCreditsVoMock, userMap);

        Assert.assertEquals(userVoMock, result);
    }

    @Test
    public void getCreditorForQuotaCreditsListTestGetsCreditorFromDatabaseAndAddsItToMapWhenMapDoesNotHaveCreditor() {
        Long creditorId = 1L;
        Map<Long, UserVO> userMap = new HashMap<>();

        Mockito.doReturn(creditorId).when(quotaCreditsVoMock).getUpdatedBy();
        Mockito.doReturn(userVoMock).when(userDaoMock).findByIdIncludingRemoved(creditorId);

        UserVO result = quotaResponseBuilderSpy.getCreditorForQuotaCreditsList(quotaCreditsVoMock, userMap);

        Assert.assertEquals(userVoMock, result);
        Assert.assertEquals(userVoMock, userMap.get(creditorId));
    }

    @Test
    public void getCreditorForQuotaCreditsTestReturnsCreditorWhenCreditorExists() {
        Long creditorId = 1L;

        Mockito.when(quotaCreditsVoMock.getUpdatedBy()).thenReturn(creditorId);
        Mockito.doReturn(userVoMock).when(userDaoMock).findByIdIncludingRemoved(creditorId);

        UserVO result = quotaResponseBuilderSpy.getCreditorForQuotaCredits(quotaCreditsVoMock);

        Assert.assertEquals(userVoMock, result);
    }

    @Test(expected = CloudRuntimeException.class)
    public void getCreditorForQuotaCreditsTestThrowsCloudRuntimeExceptionWhenCreditorDoesNotExist() {
        quotaResponseBuilderSpy.getCreditorForQuotaCredits(quotaCreditsVoMock);
    }

    @Test
    public void createQuotaCreditsResponseTestReturnsObject() {
        QuotaCreditsResponse expected = new QuotaCreditsResponse();
        expected.setCreditorUserId("test_uuid");
        expected.setCreditorUsername("test_name");
        expected.setCredit(new BigDecimal(41.5));
        expected.setCreditedOn(new Date());
        expected.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        expected.setObjectName("credit");

        Mockito.when(userVoMock.getUuid()).thenReturn(expected.getCreditorUserId());
        Mockito.when(userVoMock.getUsername()).thenReturn(expected.getCreditorUsername());
        Mockito.when(quotaCreditsVoMock.getCredit()).thenReturn(expected.getCredit());
        Mockito.when(quotaCreditsVoMock.getUpdatedOn()).thenReturn(expected.getCreditedOn());

        QuotaCreditsResponse result = quotaResponseBuilderSpy.createQuotaCreditsResponse(quotaCreditsVoMock, userVoMock);

        Assert.assertEquals(expected.getCreditorUserId(), result.getCreditorUserId());
        Assert.assertEquals(expected.getCreditorUsername(), result.getCreditorUsername());
        Assert.assertEquals(expected.getCredit(), result.getCredit());
        Assert.assertEquals(expected.getCreditedOn(), result.getCreditedOn());
        Assert.assertEquals(expected.getCurrency(), result.getCurrency());
        Assert.assertEquals(expected.getObjectName(), result.getObjectName());
    }

    @Test
    public void validateActivationRuleTestValidateActivationRuleReturnValidScriptResponse() {
        Mockito.doReturn("if (account.name == 'test') { true } else { false }").when(quotaValidateActivationRuleCmdMock).getActivationRule();
        Mockito.doReturn(QuotaTypes.getQuotaType(30)).when(quotaValidateActivationRuleCmdMock).getQuotaType();
        Mockito.doReturn(quotaValidateActivationRuleCmdMock.getActivationRule()).when(jsInterpreterHelperMock).replaceScriptVariables(Mockito.anyString(), Mockito.any());

        QuotaValidateActivationRuleResponse response = quotaResponseBuilderSpy.validateActivationRule(quotaValidateActivationRuleCmdMock);

        Assert.assertTrue(response.isValid());
    }

    @Test
    public void validateActivationRuleTestUsageTypeIncompatibleVariableReturnInvalidScriptResponse() {
        Mockito.doReturn("if (value.osName == 'test') { true } else { false }").when(quotaValidateActivationRuleCmdMock).getActivationRule();
        Mockito.doReturn(QuotaTypes.getQuotaType(30)).when(quotaValidateActivationRuleCmdMock).getQuotaType();
        Mockito.doReturn(quotaValidateActivationRuleCmdMock.getActivationRule()).when(jsInterpreterHelperMock).replaceScriptVariables(Mockito.anyString(), Mockito.any());
        Mockito.when(jsInterpreterHelperMock.getScriptVariables(quotaValidateActivationRuleCmdMock.getActivationRule())).thenReturn(Set.of("value.osName"));

        QuotaValidateActivationRuleResponse response = quotaResponseBuilderSpy.validateActivationRule(quotaValidateActivationRuleCmdMock);

        Assert.assertFalse(response.isValid());
    }

    @Test
    public void validateActivationRuleTestActivationRuleWithSyntaxErrorsReturnInvalidScriptResponse() {
        Mockito.doReturn("{ if (account.name == 'test') { true } else { false } }}").when(quotaValidateActivationRuleCmdMock).getActivationRule();
        Mockito.doReturn(QuotaTypes.getQuotaType(1)).when(quotaValidateActivationRuleCmdMock).getQuotaType();
        Mockito.doReturn(quotaValidateActivationRuleCmdMock.getActivationRule()).when(jsInterpreterHelperMock).replaceScriptVariables(Mockito.anyString(), Mockito.any());

        QuotaValidateActivationRuleResponse response = quotaResponseBuilderSpy.validateActivationRule(quotaValidateActivationRuleCmdMock);

        Assert.assertFalse(response.isValid());
    }

    @Test
    public void isScriptVariablesValidTestUnsupportedUsageTypeVariablesReturnFalse() {
        Set<String> scriptVariables = new HashSet<>(List.of("value.computingResources.cpuNumber", "account.name", "zone.id"));
        List<String> usageTypeVariables = List.of("value.virtualSize", "account.name", "zone.id");

        boolean isScriptVariablesValid = quotaResponseBuilderSpy.isScriptVariablesValid(scriptVariables, usageTypeVariables);

        Assert.assertFalse(isScriptVariablesValid);
    }

    @Test
    public void isScriptVariablesValidTestSupportedUsageTypeVariablesReturnTrue() {
        Set<String> scriptVariables = new HashSet<>(List.of("value.computingResources.cpuNumber", "account.name", "zone.id"));
        List<String> usageTypeVariables = List.of("value.computingResources.cpuNumber", "account.name", "zone.id");

        boolean isScriptVariablesValid = quotaResponseBuilderSpy.isScriptVariablesValid(scriptVariables, usageTypeVariables);

        Assert.assertTrue(isScriptVariablesValid);
    }

    @Test
    public void isScriptVariablesValidTestVariablesUnrelatedToUsageTypeReturnTrue() {
        Set<String> scriptVariables = new HashSet<>(List.of("variable1.valid", "variable2.valid.", "variable3.valid"));
        List<String> usageTypeVariables = List.of("project.name", "account.id", "domain.path");

        boolean isScriptVariablesValid = quotaResponseBuilderSpy.isScriptVariablesValid(scriptVariables, usageTypeVariables);

        Assert.assertTrue(isScriptVariablesValid);
    }

    @Test
    public void injectUsageTypeVariablesTestReturnInjectedVariables() {
        JsInterpreter interpreter = Mockito.mock(JsInterpreter.class);

        Map<String, String> formattedVariables = quotaResponseBuilderSpy.injectUsageTypeVariables(interpreter, List.of("account.name", "zone.name"));

        Assert.assertTrue(formattedVariables.containsValue("accountname"));
        Assert.assertTrue(formattedVariables.containsValue("zonename"));
    }

    private List<QuotaBalanceVO> getQuotaBalancesForTest() {
        List<QuotaBalanceVO> balances = new ArrayList<>();

        QuotaBalanceVO balance = new QuotaBalanceVO();
        balance.setUpdatedOn(new Date());
        balance.setCreditBalance(BigDecimal.valueOf(-10.42));
        balances.add(balance);

        balance = new QuotaBalanceVO();
        balance.setUpdatedOn(new Date());
        balance.setCreditBalance(BigDecimal.valueOf(-18.94));
        balances.add(balance);

        balance = new QuotaBalanceVO();
        balance.setUpdatedOn(new Date());
        balance.setCreditBalance(BigDecimal.valueOf(-29.37));
        balances.add(balance);

        return balances;
    }

    @Test
    public void createQuotaBalancesResponseTestCreateResponse() {
        List<QuotaBalanceVO> balances = getQuotaBalancesForTest();

        QuotaBalanceResponse expected = new QuotaBalanceResponse();
        expected.setObjectName("balance");
        expected.setCurrency("$");

        Mockito.doReturn(balances).when(quotaServiceMock).listQuotaBalancesForAccount(Mockito.any(), Mockito.any(), Mockito.any());
        QuotaBalanceResponse result = quotaResponseBuilderSpy.createQuotaBalanceResponse(new QuotaBalanceCmd());

        Assert.assertEquals(expected.getCurrency(), result.getCurrency());

        for (int i = 0; i < balances.size(); i++) {
            Assert.assertEquals(balances.get(i).getUpdatedOn(), result.getBalances().get(i).getDate());
            Assert.assertEquals(balances.get(i).getCreditBalance(), result.getBalances().get(i).getBalance());
        }
    }

    @Test
    public void createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformedTestUsageTypeDifferentFromNullDoNothing() {
        List<QuotaUsageJoinVO> listUsage = new ArrayList<>();

        quotaResponseBuilderSpy.createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformed(listUsage, 1);

        Assert.assertTrue(listUsage.isEmpty());
    }

    @Test
    public void createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformedTestUsageTypeIsNullAddDummyForAllQuotaTypes() {
        List<QuotaUsageJoinVO> listUsage = new ArrayList<>();
        listUsage.add(new QuotaUsageJoinVO());

        quotaResponseBuilderSpy.createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformed(listUsage, null);

        Assert.assertEquals(QuotaTypes.listQuotaTypes().size() + 1, listUsage.size());

        QuotaTypes.listQuotaTypes().entrySet().forEach(entry -> {
            Assert.assertTrue(listUsage.stream().anyMatch(usage -> usage.getUsageType() == entry.getKey() && usage.getQuotaUsed().equals(BigDecimal.ZERO)));
        });
    }

    private List<QuotaUsageJoinVO> getQuotaUsagesForTest() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");

        List<QuotaUsageJoinVO> quotaUsages = new ArrayList<>();

        QuotaUsageJoinVO quotaUsage = new QuotaUsageJoinVO();
        quotaUsage.setAccountId(1l);
        quotaUsage.setDomainId(2l);
        quotaUsage.setUsageType(3);
        quotaUsage.setQuotaUsed(BigDecimal.valueOf(10));
        try {
            quotaUsage.setStartDate(sdf.parse("2022-01-01"));
            quotaUsage.setEndDate(sdf.parse("2022-01-02"));
        } catch (ParseException ignored) {
        }
        quotaUsages.add(quotaUsage);

        quotaUsage = new QuotaUsageJoinVO();
        quotaUsage.setAccountId(4l);
        quotaUsage.setDomainId(5l);
        quotaUsage.setUsageType(3);
        quotaUsage.setQuotaUsed(null);
        try {
            quotaUsage.setStartDate(sdf.parse("2022-01-03"));
            quotaUsage.setEndDate(sdf.parse("2022-01-04"));
        } catch (ParseException ignored) {
        }
        quotaUsages.add(quotaUsage);

        quotaUsage = new QuotaUsageJoinVO();
        quotaUsage.setAccountId(6l);
        quotaUsage.setDomainId(7l);
        quotaUsage.setUsageType(3);
        quotaUsage.setQuotaUsed(BigDecimal.valueOf(5));
        try {
            quotaUsage.setStartDate(sdf.parse("2022-01-05"));
            quotaUsage.setEndDate(sdf.parse("2022-01-06"));
        } catch (ParseException ignored) {
        }
        quotaUsages.add(quotaUsage);

        return quotaUsages;
    }

    @Test
    public void createStatementItemTestReturnItem() {
        List<QuotaUsageJoinVO> quotaUsages = getQuotaUsagesForTest();

        QuotaStatementItemResponse result = quotaResponseBuilderSpy.createStatementItem(0, quotaUsages, false);

        QuotaUsageJoinVO expected = quotaUsages.get(0);
        QuotaTypes quotaTypeExpected = QuotaTypes.listQuotaTypes().get(expected.getUsageType());
        Assert.assertEquals(BigDecimal.valueOf(15), result.getQuotaUsed());
        Assert.assertEquals(quotaTypeExpected.getQuotaUnit(), result.getUsageUnit());
        Assert.assertEquals(quotaTypeExpected.getQuotaName(), result.getUsageName());
    }

    @Test
    public void getAccountIdForQuotaStatementTestReturnsProvidedAccount() {
        long providedAccountId = 200L;

        Mockito.when(accountDaoMock.findByIdIncludingRemoved(providedAccountId)).thenReturn(accountMock);
        Mockito.doNothing().when(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);

        long result = quotaResponseBuilderSpy.getAccountIdForQuotaStatement(providedAccountId, null);

        Assert.assertEquals(200L, result);
        Mockito.verify(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);
    }

    @Test
    public void getAccountIdForQuotaStatementTestReturnsNullWhenCallerIsAdminWithoutProvidedAccount() {
        Mockito.when(callerAccountMock.getType()).thenReturn(Account.Type.ADMIN);

        Long result = quotaResponseBuilderSpy.getAccountIdForQuotaStatement(-1L, null);

        assertNull(result);
        Mockito.verify(accountManagerMock, Mockito.never()).getAccount(Mockito.anyLong());
    }

    @Test
    public void getAccountIdForQuotaStatementTestReturnsNullWhenCallerIsDomainAdminWithoutProvidedAccount() {
        Mockito.when(callerAccountMock.getType()).thenReturn(Account.Type.DOMAIN_ADMIN);

        Long result = quotaResponseBuilderSpy.getAccountIdForQuotaStatement(-1L, null);

        assertNull(result);
        Mockito.verify(accountManagerMock, Mockito.never()).getAccount(Mockito.anyLong());
    }

    @Test
    public void getAccountIdForQuotaStatementTestReturnsFallbackAccountWhenNoAccountProvidedAndCallerIsNotAdmin() {
        Mockito.when(callerAccountMock.getType()).thenReturn(Account.Type.NORMAL);

        Mockito.when(accountDaoMock.findByIdIncludingRemoved(300L)).thenReturn(accountMock);
        Mockito.doNothing().when(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);

        long result = quotaResponseBuilderSpy.getAccountIdForQuotaStatement(-1L, 300L);

        assertEquals(300L, result);
        Mockito.verify(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);
    }

    @Test
    public void getAccountIdForQuotaStatementTestAccessDeniedForProvidedAccount() {
        Mockito.when(accountDaoMock.findByIdIncludingRemoved(200L)).thenReturn(accountMock);
        Mockito.doThrow(new PermissionDeniedException("Access denied"))
                .when(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);

        Assert.assertThrows(PermissionDeniedException.class,
                () -> quotaResponseBuilderSpy.getAccountIdForQuotaStatement(200L, null));
        Mockito.verify(accountManagerMock).checkAccess(callerAccountMock, null, false, accountMock);
    }

    @Test
    public void getDomainIdsForQuotaStatementTestReturnsNullPairWhenAccountIsProvided() {
        Pair<Long, List<Long>> result = quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(100L, null, false);

        assertNull(result.first());
        assertNull(result.second());
        Mockito.verify(domainDaoMock, Mockito.never()).findByIdIncludingRemoved(Mockito.anyLong());
    }

    @Test
    public void getDomainIdsForQuotaStatementTestReturnsProvidedDomainIdNonRecursively() {
        Mockito.when(domainDaoMock.findByIdIncludingRemoved(5L)).thenReturn(domainVoMock);
        Mockito.doNothing().when(accountManagerMock).checkAccess(callerAccountMock, domainVoMock);

        Pair<Long, List<Long>> result = quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(null, 5L, false);

        assertEquals(5L, (long) result.first());
        assertEquals(List.of(5L), result.second());
        Mockito.verify(accountManagerMock).checkAccess(callerAccountMock, domainVoMock);
    }

    @Test
    public void getDomainIdsForQuotaStatementTestReturnsCallerDomainNonRecursively() {
        Mockito.when(callerAccountMock.getDomainId()).thenReturn(7L);

        Pair<Long, List<Long>> result = quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(null, null, false);

        assertEquals(7L, (long) result.first());
        assertEquals(List.of(7L), result.second());
        Mockito.verify(domainDaoMock, Mockito.never()).findByIdIncludingRemoved(Mockito.anyLong());
    }

    @Test
    public void getDomainIdsForQuotaStatementTestReturnsProvidedDomainRecursively() {
        List<Long> domainAndChildren = List.of(5L, 10L, 15L);
        Mockito.when(domainDaoMock.findByIdIncludingRemoved(5L)).thenReturn(domainVoMock);
        Mockito.when(domainDaoMock.getDomainAndChildrenIds(5L)).thenReturn(domainAndChildren);
        Mockito.doNothing().when(accountManagerMock).checkAccess(callerAccountMock, domainVoMock);

        Pair<Long, List<Long>> result = quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(null, 5L, true);

        assertEquals(5L, (long) result.first());
        assertEquals(domainAndChildren, result.second());
        Mockito.verify(domainDaoMock).getDomainAndChildrenIds(5L);
    }

    @Test
    public void getDomainIdsForQuotaStatementReturnsCallerDomainRecursively() {
        List<Long> domainAndChildren = List.of(1L, 2L, 3L);
        Mockito.when(callerAccountMock.getDomainId()).thenReturn(1L);

        Mockito.when(domainDaoMock.getDomainAndChildrenIds(1L)).thenReturn(domainAndChildren);

        Pair<Long, List<Long>> result = quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(null, null, true);

        assertEquals(1L, (long) result.first());
        assertEquals(domainAndChildren, result.second());
        Mockito.verify(domainDaoMock).getDomainAndChildrenIds(1L);
    }

    @Test
    public void getDomainIdsForQuotaStatementTestThrowsAccessDeniedForProvidedDomain() {
        Mockito.when(domainDaoMock.findByIdIncludingRemoved(5L)).thenReturn(domainVoMock);
        Mockito.doThrow(new PermissionDeniedException("Access denied"))
                .when(accountManagerMock).checkAccess(callerAccountMock, domainVoMock);

        Assert.assertThrows(PermissionDeniedException.class,
                () -> quotaResponseBuilderSpy.getDomainIdsForQuotaStatement(null, 5L, false));
        Mockito.verify(accountManagerMock).checkAccess(callerAccountMock, domainVoMock);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void retrieveResourceTestThrowsExceptionForInvalidUsageType() {
        Integer invalidUsageType = 999;
        quotaResponseBuilderSpy.retrieveResource("validUuid", invalidUsageType);
    }

    @Test
    public void retrieveResourceTestReturnsNullForNonexistentResource() {
        String invalidUuid = "nonexistentUuid";
        Integer validUsageType = QuotaTypes.ALLOCATED_VM;

        Mockito.doReturn(null).when(entityManagerMock).findByUuidIncludingRemoved(Mockito.any(), Mockito.eq(invalidUuid));
        InternalIdentity result = quotaResponseBuilderSpy.retrieveResource(invalidUuid, validUsageType);

        Assert.assertNull(result);
    }

    @Test
    public void retrieveResourceTestReturnsCorrectResource() {
        String validUuid = "validUuid";
        Integer validUsageType = QuotaTypes.ALLOCATED_VM;
        InternalIdentity mockResource = Mockito.mock(InternalIdentity.class);

        Mockito.doReturn(mockResource).when(entityManagerMock).findByUuidIncludingRemoved(Mockito.any(), Mockito.eq(validUuid));

        InternalIdentity result = quotaResponseBuilderSpy.retrieveResource(validUuid, validUsageType);

        Assert.assertNotNull(result);
        Assert.assertEquals(mockResource, result);
    }

    @Test
    public void createQuotaResourceStatementTestPrivateGatewayBytesSearchByNetwork() {
        QuotaResourceStatementCmd cmd = Mockito.mock(QuotaResourceStatementCmd.class);
        Mockito.doReturn("networkUuid").when(cmd).getId();
        Mockito.doReturn(new Date(0)).when(cmd).getStartDate();
        Mockito.doReturn(new Date()).when(cmd).getEndDate();
        InternalIdentity network = Mockito.mock(InternalIdentity.class);
        Mockito.doReturn(10L).when(network).getId();
        Mockito.doReturn(network).when(quotaResponseBuilderSpy).retrieveResource(Mockito.eq("networkUuid"), Mockito.anyInt());
        Mockito.doReturn(1L).when(quotaResponseBuilderSpy).getAccountIdForQuotaStatement(Mockito.anyLong(), Mockito.any());
        Mockito.doReturn(new Pair<>(null, null)).when(quotaResponseBuilderSpy).getDomainIdsForQuotaStatement(Mockito.any(), Mockito.any(), Mockito.anyBoolean());
        Mockito.doReturn(new Pair<>(new ArrayList<>(), 0)).when(quotaTariffDaoMock).listQuotaTariffs(Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.any(),
                Mockito.any(), Mockito.anyBoolean(), Mockito.any(), Mockito.any());

        for (int usageType : List.of(QuotaTypes.PRIVATE_GATEWAY_BYTES_SENT, QuotaTypes.PRIVATE_GATEWAY_BYTES_RECEIVED)) {
            Mockito.doReturn(usageType).when(cmd).getUsageType();
            quotaResponseBuilderSpy.createQuotaResourceStatement(cmd);
            Mockito.verify(quotaUsageJoinDaoMock).findQuotaUsage(Mockito.eq(1L), Mockito.isNull(), Mockito.eq(usageType), Mockito.isNull(), Mockito.eq(10L),
                    Mockito.isNull(), Mockito.any(), Mockito.any(), Mockito.isNull());
        }
    }

    @Test
    public void lockOrUnlockAccountIfRequiredTestPositiveBalanceUnlocksAccount() {
        Mockito.doReturn(Account.State.LOCKED).when(accountMock).getState();

        quotaResponseBuilderSpy.lockOrUnlockAccountIfRequired(BigDecimal.TEN, accountMock, true);

        Mockito.verify(accountManagerMock).enableAccount(accountMock.getAccountName(), domainVoMock.getId(), accountMock.getId());
        Mockito.verify(accountManagerMock, Mockito.never()).lockAccount(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong());
    }

    @Test
    public void lockOrUnlockAccountIfRequiredTestNegativeBalanceLocksAccount() {
        Mockito.doReturn(Account.State.ENABLED).when(accountMock).getState();
        Mockito.doReturn(true).when(quotaManagerMock).isLockable(accountMock);

        quotaResponseBuilderSpy.lockOrUnlockAccountIfRequired(BigDecimal.valueOf(-10), accountMock, true);

        Mockito.verify(accountManagerMock).lockAccount(accountMock.getAccountName(), domainVoMock.getId(), accountMock.getId());
        Mockito.verify(accountManagerMock, Mockito.never()).enableAccount(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong());
    }

    @Test
    public void addQuotaCreditsTestValidParameters() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Mockito.doReturn(10D).when(cmd).getValue();
        Mockito.doReturn(BigDecimal.TEN).when(quotaCreditsVoMock).getCredit();
        Mockito.doReturn(accountMock).when(accountDaoMock).findById(Mockito.anyLong());
        Mockito.doReturn(null).when(quotaBalanceDaoMock).findLaterBalanceEntry(Mockito.anyLong(), Mockito.anyLong(),
                Mockito.any());
        Mockito.doReturn(quotaCreditsVoMock).when(quotaResponseBuilderSpy).persistQuotaCredits(Mockito.any(), Mockito.anyDouble(),
                Mockito.any(), Mockito.any(), Mockito.anyBoolean());
        Mockito.doReturn(userVoMock).when(quotaResponseBuilderSpy).getCreditorForQuotaCredits(Mockito.any());

        QuotaCreditsResponse response = quotaResponseBuilderSpy.addQuotaCredits(cmd);

        Assert.assertEquals(BigDecimal.TEN, response.getCredit());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void addQuotaCreditsTestThrowsExceptionWhenValueIsNull() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Mockito.doReturn(null).when(cmd).getValue();

        quotaResponseBuilderSpy.addQuotaCredits(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void addQuotaCreditsTestThrowsExceptionWhenDepositDateIsIncorrect() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Mockito.doReturn(100.0).when(cmd).getValue();
        Mockito.doReturn(accountMock).when(accountDaoMock).findById(Mockito.anyLong());
        Mockito.doReturn(quotaBalanceVoMock).when(quotaBalanceDaoMock).findLaterBalanceEntry(Mockito.anyLong(), Mockito.anyLong(), Mockito.any());

        quotaResponseBuilderSpy.addQuotaCredits(cmd);
    }

    @Test
    public void persistQuotaCreditsTestSavesCreditsAndBalanceSuccessfully() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Long accountId = 1L;
        Long domainId = 2L;
        Double value = 10D;
        Date depositedOn = new Date();
        AccountVO account = Mockito.mock(AccountVO.class);
        BigDecimal currentBalance = BigDecimal.ZERO;

        Mockito.doReturn(accountId).when(account).getId();
        Mockito.doReturn(domainId).when(account).getDomainId();
        Mockito.doReturn(null).when(cmd).getQuotaEnforce();
        Mockito.doReturn(null).when(cmd).getMinBalance();
        Mockito.when(quotaCreditsDaoMock.saveCredits(Mockito.any(QuotaCreditsVO.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(quotaBalanceDaoMock.getLastQuotaBalance(accountId, domainId)).thenReturn(currentBalance);

        QuotaCreditsVO result = quotaResponseBuilderSpy.persistQuotaCredits(cmd, value, depositedOn, account, false);

        Assert.assertNotNull(result);
        Assert.assertEquals(BigDecimal.TEN, result.getCredit());
        Assert.assertEquals(accountId, result.getAccountId());
        Assert.assertEquals(depositedOn, result.getUpdatedOn());
        Mockito.verify(quotaServiceMock).saveQuotaAccount(account, currentBalance, depositedOn);
        Mockito.verify(quotaServiceMock, Mockito.never()).setLockAccount(Mockito.anyLong(), Mockito.anyBoolean());
        Mockito.verify(quotaServiceMock, Mockito.never()).setMinBalance(Mockito.anyLong(), Mockito.anyDouble());
        Mockito.verify(quotaResponseBuilderSpy, Mockito.never()).lockOrUnlockAccountIfRequired(Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    public void persistQuotaCreditsTestCallsSetLockAccountWhenQuotaEnforceProvided() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Long accountId = 1L;
        Double value = 100.0;
        Date depositedOn = new Date();
        AccountVO account = Mockito.mock(AccountVO.class);

        Mockito.doReturn(accountId).when(account).getId();
        Mockito.when(cmd.getQuotaEnforce()).thenReturn(Boolean.TRUE);
        Mockito.when(quotaCreditsDaoMock.saveCredits(Mockito.any(QuotaCreditsVO.class))).thenAnswer(invocation -> invocation.getArgument(0));

        quotaResponseBuilderSpy.persistQuotaCredits(cmd, value, depositedOn, account, false);

        Mockito.verify(quotaServiceMock).setLockAccount(accountId, Boolean.TRUE);
    }

    @Test
    public void persistQuotaCreditsTestCallsSetMinBalanceWhenProvided() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Long accountId = 1L;
        Double value = 100.0;
        Date depositedOn = new Date();
        AccountVO account = Mockito.mock(AccountVO.class);

        Mockito.when(cmd.getMinBalance()).thenReturn(50.0);
        Mockito.doReturn(accountId).when(account).getId();
        Mockito.when(quotaCreditsDaoMock.saveCredits(Mockito.any(QuotaCreditsVO.class))).thenAnswer(invocation -> invocation.getArgument(0));

        quotaResponseBuilderSpy.persistQuotaCredits(cmd, value, depositedOn, account, false);

        Mockito.verify(quotaServiceMock).setMinBalance(accountId, 50.0);
    }

    @Test
    public void persistQuotaCreditsTestLocksOrUnlocksAccountWhenEnforcementIsEnabledGlobally() {
        QuotaCreditsCmd cmd = Mockito.mock(QuotaCreditsCmd.class);
        Long accountId = 1L;
        Long domainId = 2L;
        Double value = 100.0;
        Date depositedOn = new Date();
        AccountVO account = Mockito.mock(AccountVO.class);
        BigDecimal currentBalance = BigDecimal.ZERO;

        Mockito.doReturn(accountId).when(account).getId();
        Mockito.doReturn(domainId).when(account).getDomainId();
        Mockito.when(cmd.getMinBalance()).thenReturn(50.0);
        Mockito.when(quotaCreditsDaoMock.saveCredits(Mockito.any(QuotaCreditsVO.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(quotaBalanceDaoMock.getLastQuotaBalance(accountId, domainId)).thenReturn(currentBalance);

        quotaResponseBuilderSpy.persistQuotaCredits(cmd, value, depositedOn, account, true);

        Mockito.verify(quotaResponseBuilderSpy).lockOrUnlockAccountIfRequired(currentBalance, account, false);
    }

    @Test
    public void createQuotaConsumptionHistoryTestReturnsNullForZeroQuotaUsed() {
        List<QuotaStatementItemHistoryResponse> result = quotaResponseBuilderSpy.createQuotaConsumptionHistory(new ArrayList<>(), BigDecimal.ZERO);

        Assert.assertNull(result);
    }

    @Test
    public void createQuotaConsumptionHistoryTestIgnoresNullQuotaUsed() {
        Date now = new Date();

        List<QuotaUsageJoinVO> usageRecords = new ArrayList<>();
        QuotaUsageJoinVO record1 = new QuotaUsageJoinVO();
        record1.setStartDate(now);
        record1.setEndDate(now);
        record1.setQuotaUsed(null);
        record1.setUsageItemId(10L);

        QuotaUsageJoinVO record2 = new QuotaUsageJoinVO();
        record2.setStartDate(new Date(now.getTime() + 1000));
        record2.setEndDate(new Date(now.getTime() + 1000));
        record2.setQuotaUsed(BigDecimal.valueOf(10));
        record2.setUsageItemId(11L);

        usageRecords.add(record1);
        usageRecords.add(record2);

        BigDecimal totalQuotaUsed = BigDecimal.valueOf(10);

        List<QuotaStatementItemHistoryResponse> result = quotaResponseBuilderSpy.createQuotaConsumptionHistory(usageRecords, totalQuotaUsed);

        Assert.assertNotNull(result);
        Assert.assertEquals(1, result.size());
        Assert.assertEquals(BigDecimal.valueOf(10), result.get(0).getQuotaConsumed());
    }

    @Test
    public void createQuotaConsumptionHistoryTestCorrectlyAggregatesRecords() {
        List<QuotaUsageJoinVO> usageRecords = new ArrayList<>();
        Date now = new Date();

        QuotaUsageJoinVO record1 = new QuotaUsageJoinVO();
        record1.setStartDate(now);
        record1.setEndDate(new Date(now.getTime() + 1000));
        record1.setQuotaUsed(BigDecimal.valueOf(5));
        record1.setUsageItemId(10L);

        QuotaUsageJoinVO record2 = new QuotaUsageJoinVO();
        record2.setStartDate(new Date(now.getTime() + 2000));
        record2.setEndDate(new Date(now.getTime() + 3000));
        record2.setQuotaUsed(BigDecimal.valueOf(15));
        record2.setUsageItemId(11L);

        QuotaUsageJoinVO record3 = new QuotaUsageJoinVO();
        record3.setStartDate(new Date(now.getTime() + 2000));
        record3.setEndDate(new Date(now.getTime() + 3000));
        record3.setQuotaUsed(BigDecimal.valueOf(5));
        record3.setUsageItemId(11L);

        usageRecords.add(record1);
        usageRecords.add(record2);
        usageRecords.add(record3);

        BigDecimal totalQuotaUsed = BigDecimal.valueOf(25);

        List<QuotaStatementItemHistoryResponse> result = quotaResponseBuilderSpy.createQuotaConsumptionHistory(usageRecords, totalQuotaUsed);

        Assert.assertNotNull(result);
        Assert.assertEquals(2, result.size());

        QuotaStatementItemHistoryResponse firstHistory = result.get(0);
        QuotaStatementItemHistoryResponse secondHistory = result.get(1);

        Assert.assertEquals(BigDecimal.valueOf(5), firstHistory.getQuotaConsumed());
        Assert.assertEquals(record1.getStartDate(), firstHistory.getStartDate());
        Assert.assertEquals(record1.getEndDate(), firstHistory.getEndDate());

        Assert.assertEquals(BigDecimal.valueOf(20), secondHistory.getQuotaConsumed());
        Assert.assertEquals(record2.getStartDate(), secondHistory.getStartDate());
        Assert.assertEquals(record2.getEndDate(), secondHistory.getEndDate());
    }
}
