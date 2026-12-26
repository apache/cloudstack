//Licensed to the Apache Software Foundation (ASF) under one
//or more contributor license agreements.  See the NOTICE file
//distributed with this work for additional information
//regarding copyright ownership.  The ASF licenses this file
//to you under the Apache License, Version 2.0 (the
//"License"); you may not use this file except in compliance
//with the License.  You may obtain a copy of the License at
//
//http://www.apache.org/licenses/LICENSE-2.0
//
//Unless required by applicable law or agreed to in writing,
//software distributed under the License is distributed on an
//"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
//KIND, either express or implied.  See the License for the
//specific language governing permissions and limitations
//under the License.
package org.apache.cloudstack.api.response;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.inject.Inject;

import com.cloud.domain.Domain;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.event.ActionEvent;
import com.cloud.event.EventTypes;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.VpnUserVO;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.VpnUserDao;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.network.security.SecurityGroupVO;
import com.cloud.network.security.dao.SecurityGroupDao;
import com.cloud.network.vpc.VpcGatewayVO;
import com.cloud.network.vpc.VpcVO;
import com.cloud.network.vpc.dao.VpcGatewayDao;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.storage.BucketVO;
import com.cloud.storage.dao.BucketDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.SnapshotVO;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.UserDao;
import com.cloud.user.User;
import com.cloud.user.UserVO;
import com.cloud.utils.DateUtil;
import com.cloud.utils.Pair;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.db.TransactionLegacy;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.acl.ControlledEntity;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.InternalIdentity;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.command.QuotaBalanceCmd;
import org.apache.cloudstack.api.command.QuotaConfigureEmailCmd;
import org.apache.cloudstack.api.command.QuotaCreditsCmd;
import org.apache.cloudstack.api.command.QuotaCreditsListCmd;
import org.apache.cloudstack.api.command.QuotaEmailTemplateListCmd;
import org.apache.cloudstack.api.command.QuotaEmailTemplateUpdateCmd;
import org.apache.cloudstack.api.command.QuotaPresetVariablesListCmd;
import org.apache.cloudstack.api.command.QuotaResourceStatementCmd;
import org.apache.cloudstack.api.command.QuotaStatementCmd;
import org.apache.cloudstack.api.command.QuotaSummaryCmd;
import org.apache.cloudstack.api.command.QuotaTariffCreateCmd;
import org.apache.cloudstack.api.command.QuotaTariffListCmd;
import org.apache.cloudstack.api.command.QuotaTariffUpdateCmd;
import org.apache.cloudstack.api.command.QuotaValidateActivationRuleCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.discovery.ApiDiscoveryService;
import org.apache.cloudstack.jsinterpreter.JsInterpreterHelper;
import org.apache.cloudstack.quota.QuotaManager;
import org.apache.cloudstack.quota.QuotaManagerImpl;
import org.apache.cloudstack.quota.QuotaService;
import org.apache.cloudstack.quota.QuotaStatement;
import org.apache.cloudstack.quota.activationrule.presetvariables.ComputingResources;
import org.apache.cloudstack.quota.activationrule.presetvariables.GenericPresetVariable;
import org.apache.cloudstack.quota.activationrule.presetvariables.PresetVariableDefinition;
import org.apache.cloudstack.quota.activationrule.presetvariables.PresetVariables;
import org.apache.cloudstack.quota.activationrule.presetvariables.ResourceCounting;
import org.apache.cloudstack.quota.activationrule.presetvariables.Value;
import org.apache.cloudstack.quota.constant.QuotaConfig;
import org.apache.cloudstack.quota.constant.QuotaTypes;

import org.apache.cloudstack.quota.dao.QuotaAccountDao;
import org.apache.cloudstack.quota.dao.QuotaBalanceDao;
import org.apache.cloudstack.quota.dao.QuotaCreditsDao;
import org.apache.cloudstack.quota.dao.QuotaEmailConfigurationDao;
import org.apache.cloudstack.quota.dao.QuotaEmailTemplatesDao;
import org.apache.cloudstack.quota.dao.QuotaSummaryDao;
import org.apache.cloudstack.quota.dao.QuotaTariffDao;
import org.apache.cloudstack.quota.dao.QuotaTariffUsageDao;
import org.apache.cloudstack.quota.dao.QuotaUsageDao;
import org.apache.cloudstack.quota.dao.QuotaUsageJoinDao;
import org.apache.cloudstack.quota.dao.VpcDao;
import org.apache.cloudstack.quota.vo.QuotaAccountVO;
import org.apache.cloudstack.quota.vo.QuotaBalanceVO;
import org.apache.cloudstack.quota.vo.QuotaCreditsVO;
import org.apache.cloudstack.quota.vo.QuotaEmailConfigurationVO;
import org.apache.cloudstack.quota.vo.QuotaEmailTemplatesVO;
import org.apache.cloudstack.quota.vo.QuotaSummaryVO;
import org.apache.cloudstack.quota.vo.QuotaTariffUsageVO;
import org.apache.cloudstack.quota.vo.QuotaTariffVO;
import org.apache.cloudstack.quota.vo.QuotaUsageJoinVO;
import org.apache.cloudstack.quota.vo.QuotaUsageResourceVO;
import org.apache.cloudstack.usage.UsageTypes;
import org.apache.cloudstack.utils.jsinterpreter.JsInterpreter;
import org.apache.cloudstack.utils.reflectiontostringbuilderutils.ReflectionToStringBuilderUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.compress.utils.Sets;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Component;

@Component
public class QuotaResponseBuilderImpl implements QuotaResponseBuilder {
    protected Logger logger = LogManager.getLogger(getClass());

    @Inject
    private QuotaTariffDao _quotaTariffDao;
    @Inject
    private QuotaBalanceDao _quotaBalanceDao;
    @Inject
    private QuotaCreditsDao quotaCreditsDao;
    @Inject
    private QuotaUsageDao quotaUsageDao;
    @Inject
    private QuotaEmailTemplatesDao _quotaEmailTemplateDao;

    @Inject
    private UserDao _userDao;
    @Inject
    private QuotaService _quotaService;
    @Inject
    private AccountDao _accountDao;
    @Inject
    private QuotaAccountDao quotaAccountDao;
    @Inject
    private DomainDao domainDao;
    @Inject
    private AccountManager _accountMgr;
    @Inject
    private QuotaStatement quotaStatement;
    @Inject
    private QuotaManager _quotaManager;
    @Inject
    private QuotaEmailConfigurationDao quotaEmailConfigurationDao;
    @Inject
    private QuotaSummaryDao quotaSummaryDao;
    @Inject
    private JsInterpreterHelper jsInterpreterHelper;
    @Inject
    private ApiDiscoveryService apiDiscoveryService;
    @Inject
    private IPAddressDao ipAddressDao;
    @Inject
    private NetworkDao networkDao;
    @Inject
    private VpcDao vpcDao;
    @Inject
    private VpcGatewayDao vpcGatewayDao;
    @Inject
    private NetworkOfferingDao networkOfferingDao;
    @Inject
    private SnapshotDao snapshotDao;
    @Inject
    private VMInstanceDao vmInstanceDao;
    @Inject
    private VMTemplateDao vmTemplateDao;
    @Inject
    private VolumeDao volumeDao;
    @Inject
    private BucketDao bucketDao;
    @Inject
    private VpnUserDao vpnUserDao;
    @Inject
    private LoadBalancerDao loadBalancerDao;
    @Inject
    private PortForwardingRulesDao portForwardingRulesDao;
    @Inject
    private SecurityGroupDao securityGroupDao;
    @Inject
    private QuotaUsageJoinDao quotaUsageJoinDao;
    @Inject
    private QuotaTariffUsageDao quotaTariffUsageDao;
    @Inject
    private EntityManager entityMgr;

    private final Class<?>[] assignableClasses = {GenericPresetVariable.class, ComputingResources.class, ResourceCounting.class};

    private Set<Account.Type> accountTypesThatCanListAllQuotaSummaries = Sets.newHashSet(Account.Type.ADMIN, Account.Type.DOMAIN_ADMIN);

    @Override
    public QuotaTariffResponse createQuotaTariffResponse(QuotaTariffVO tariff, boolean returnActivationRule) {
        final QuotaTariffResponse response = new QuotaTariffResponse();
        response.setUsageType(tariff.getUsageType());
        response.setUsageName(tariff.getUsageName());
        response.setUsageUnit(tariff.getUsageUnit());
        response.setUsageDiscriminator(tariff.getUsageDiscriminator());
        response.setTariffValue(tariff.getCurrencyValue());
        response.setEffectiveOn(tariff.getEffectiveOn());
        response.setUsageTypeDescription(tariff.getUsageTypeDescription());
        response.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        response.setName(tariff.getName());
        response.setEndDate(tariff.getEndDate());
        response.setDescription(tariff.getDescription());
        response.setId(tariff.getUuid());
        response.setRemoved(tariff.getRemoved());
        response.setPosition(tariff.getPosition());
        if (returnActivationRule) {
            response.setActivationRule(tariff.getActivationRule());
        }
        return response;
    }

    @Override
    public Pair<List<QuotaSummaryResponse>, Integer> createQuotaSummaryResponse(QuotaSummaryCmd cmd) {
        Account caller = CallContext.current().getCallingAccount();

        if (!accountTypesThatCanListAllQuotaSummaries.contains(caller.getType()) || !cmd.isListAll()) {
            return getQuotaSummaryResponse(cmd.getEntityOwnerId(), null, null, cmd);
        }

        return getQuotaSummaryResponseWithListAll(cmd, caller);
    }

    protected Pair<List<QuotaSummaryResponse>, Integer> getQuotaSummaryResponseWithListAll(QuotaSummaryCmd cmd, Account caller) {
        Long domainId = cmd.getDomainId();
        if (domainId != null) {
            DomainVO domain = domainDao.findByIdIncludingRemoved(domainId);
            if (domain == null) {
                throw new InvalidParameterValueException(String.format("Domain [%s] does not exist.", domainId));
            }
        }

        String domainPath = getDomainPathByDomainIdForDomainAdmin(caller);

        Long accountId = cmd.getEntityOwnerId();
        if (accountId == -1) {
            accountId = cmd.isListAll() ? null : caller.getAccountId();
        }

        return getQuotaSummaryResponse(accountId, domainId, domainPath, cmd);
    }

    /**
     * Retrieves the domain path of the caller's domain (if the caller is Domain Admin) for filtering in the quota summary query.
     * @return null if the caller is an Admin or the domain path of the caller's domain if the caller is a Domain Admin.
     * @throws InvalidParameterValueException if it cannot find the domain.
     */
    protected String getDomainPathByDomainIdForDomainAdmin(Account caller) {
        if (caller.getType() != Account.Type.DOMAIN_ADMIN) {
            return null;
        }

        Long domainId = caller.getDomainId();
        Domain domain = domainDao.findById(domainId);
        _accountMgr.checkAccess(caller, domain);

        if (domain == null) {
            throw new InvalidParameterValueException(String.format("Domain ID [%s] is invalid.", domainId));
        }

        return domain.getPath();
    }

    /**
     * Returns a <code>List</code> of <code>QuotaSummaryResponse</code> based on the provided parameters.
     * @param accountId ID of the Account to return the summaries for. If <code>-1</code>, either because no specific
     *                  Account was provided, or list all is disabled, then the summary is generated for the calling Account.
     * @param domainId ID of the Domain to return the summaries for.
     * @param domainPath path of the Domain to return the summaries for.
     */
    protected Pair<List<QuotaSummaryResponse>, Integer> getQuotaSummaryResponse(Long accountId, Long domainId, String domainPath, QuotaSummaryCmd cmd) {
        if (accountId != null && accountId == -1) {
            accountId = CallContext.current().getCallingAccountId();
        }

        Pair<List<QuotaSummaryVO>, Integer> pairSummaries = quotaSummaryDao.listQuotaSummariesForAccountAndOrDomain(accountId, cmd.getKeyword(), domainId, domainPath,
                cmd.getAccountStateToShow(), cmd.getStartIndex(), cmd.getPageSizeVal());
        List<QuotaSummaryVO> summaries = pairSummaries.first();

        if (CollectionUtils.isEmpty(summaries)) {
            logger.info("There are no summaries to list for parameters [{}].", ReflectionToStringBuilderUtils.reflectOnlySelectedFields(cmd, "accountName", "domainId", "listAll", "page", "pageSize"));
            return new Pair<>(new ArrayList<>(), 0);
        }

        List<QuotaSummaryResponse> responses = summaries.stream().map(this::getQuotaSummaryResponse).collect(Collectors.toList());

        return new Pair<>(responses, pairSummaries.second());
    }

    protected QuotaSummaryResponse getQuotaSummaryResponse(QuotaSummaryVO summary) {
        QuotaSummaryResponse response = new QuotaSummaryResponse();
        Account account = _accountDao.findByUuidIncludingRemoved(summary.getAccountUuid());

        Calendar[] period = quotaStatement.getCurrentStatementTime();
        Date startDate = period[0].getTime();
        Date endDate = period[1].getTime();
        BigDecimal quotaUsage = quotaUsageDao.findTotalQuotaUsage(account.getAccountId(), account.getDomainId(), null, startDate, endDate);

        response.setQuotaUsage(quotaUsage);
        response.setStartDate(startDate);
        response.setEndDate(endDate);
        response.setAccountId(summary.getAccountUuid());
        response.setAccountName(summary.getAccountName());
        response.setDomainId(summary.getDomainUuid());
        response.setDomainPath(summary.getDomainPath());
        response.setBalance(summary.getQuotaBalance());
        response.setState(summary.getAccountState());
        response.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        response.setQuotaEnabled(QuotaConfig.QuotaAccountEnabled.valueIn(account.getId()));
        response.setDomainRemoved(summary.getDomainRemoved() != null);
        response.setAccountRemoved(summary.getAccountRemoved() != null);
        response.setObjectName("summary");

        if (summary.getProjectUuid() != null) {
            response.setProjectId(summary.getProjectUuid());
            response.setProjectName(summary.getProjectName());
            response.setProjectRemoved(summary.getProjectRemoved() != null);
        }

        return response;
    }

    public boolean isUserAllowedToSeeActivationRules(User user) {
        List<ApiDiscoveryResponse> apiList = (List<ApiDiscoveryResponse>) apiDiscoveryService.listApis(user, null, null).getResponses();
        return apiList.stream().anyMatch(response -> StringUtils.equalsAny(response.getName(), "quotaTariffCreate", "quotaTariffUpdate"));
    }

    @Override
    public QuotaBalanceResponse createQuotaBalanceResponse(QuotaBalanceCmd cmd) {
        List<QuotaBalanceVO> quotaBalances = _quotaService.listQuotaBalancesForAccount(cmd.getEntityOwnerId(), cmd.getStartDate(), cmd.getEndDate());

        List<QuotaBalanceResponse> balances = quotaBalances.stream()
                .map(balance -> new QuotaBalanceResponse(balance.getUpdatedOn(), balance.getCreditBalance()))
                .collect(Collectors.toList());

        QuotaBalanceResponse response = new QuotaBalanceResponse();
        response.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        response.setBalances(balances);

        return response;
    }

    @Override
    public QuotaStatementResponse createQuotaStatementResponse(QuotaStatementCmd cmd) {
        Long accountId = getAccountIdForQuotaStatement(cmd.getEntityOwnerId(), null);
        Pair<Long, List<Long>> baseDomainAndFilteredDomains = getDomainIdsForQuotaStatement(accountId, cmd.getDomainId(), cmd.isRecursive());
        List<QuotaUsageJoinVO> quotaUsages = _quotaService.getQuotaUsage(accountId, null, baseDomainAndFilteredDomains.second(), cmd.getUsageType(), cmd.getStartDate(), cmd.getEndDate());

        logger.debug("Creating quota statement from [{}] usage records for parameters [{}].", quotaUsages.size(),
                ReflectionToStringBuilderUtils.reflectOnlySelectedFields(cmd, "accountName", "accountId", "projectId", "domainId", "startDate", "endDate", "usageType", "showResources"));
        createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformed(quotaUsages, cmd.getUsageType());

        Map<Integer, List<QuotaUsageJoinVO>> recordsPerUsageTypes = quotaUsages.stream()
                .sorted(Comparator.comparingInt(QuotaUsageJoinVO::getUsageType))
                .collect(Collectors.groupingBy(QuotaUsageJoinVO::getUsageType));

        List<QuotaStatementItemResponse> items = new ArrayList<>();
        recordsPerUsageTypes.forEach((key, value) -> items.add(createStatementItem(key, value, cmd.isShowResources())));

        QuotaStatementResponse statement = new QuotaStatementResponse();
        statement.setLineItem(items);
        statement.setTotalQuota(items.stream().map(QuotaStatementItemResponse::getQuotaUsed).reduce(BigDecimal.ZERO, BigDecimal::add));
        statement.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        statement.setObjectName("statement");

        if (accountId != null) {
            Account account = _accountDao.findByIdIncludingRemoved(accountId);
            statement.setAccountId(account.getUuid());
            statement.setAccountName(account.getAccountName());
        }
        Long baseDomainId = baseDomainAndFilteredDomains.first();
        if (baseDomainId != null) {
            DomainVO domain = domainDao.findByIdIncludingRemoved(baseDomainId);
            statement.setDomainId(domain.getUuid());
        }

        return statement;
    }

    protected void createDummyRecordForEachQuotaTypeIfUsageTypeIsNotInformed(List<QuotaUsageJoinVO> quotaUsages, Integer usageType) {
        if (usageType != null) {
            logger.debug("As the usage type [{}] was informed as parameter of the API quotaStatement, we will not create dummy records.", usageType);
            return;

        }

        for (Integer quotaType : QuotaTypes.listQuotaTypes().keySet()) {
            QuotaUsageJoinVO dummy = new QuotaUsageJoinVO();
            dummy.setUsageType(quotaType);
            dummy.setQuotaUsed(BigDecimal.ZERO);
            quotaUsages.add(dummy);
        }
    }

    protected QuotaStatementItemResponse createStatementItem(int usageType, List<QuotaUsageJoinVO> usageRecords, boolean showResources) {
        QuotaUsageJoinVO firstRecord = usageRecords.get(0);
        int type = firstRecord.getUsageType();

        QuotaTypes quotaType = QuotaTypes.listQuotaTypes().get(type);

        QuotaStatementItemResponse item = new QuotaStatementItemResponse(type);

        BigDecimal quotaUsed = usageRecords.stream().map(QuotaUsageJoinVO::getQuotaUsed).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        item.setQuotaUsed(quotaUsed);
        item.setUsageUnit(quotaType.getQuotaUnit());
        item.setUsageName(quotaType.getQuotaName());

        if (showResources) {
            setStatementItemResources(item, usageType, usageRecords);
        } else {
            List<QuotaStatementItemHistoryResponse> history = createQuotaConsumptionHistory(usageRecords, quotaUsed);
            item.setHistory(history);
        }

        return item;
    }

    protected void setStatementItemResources(QuotaStatementItemResponse statementItem, int usageType, List<QuotaUsageJoinVO> quotaUsageRecords) {
        List<QuotaStatementItemResourceResponse> itemDetails = new ArrayList<>();

        Map<Long, List<QuotaUsageJoinVO>> quotaUsagesAggregatedByResourceId = quotaUsageRecords
                .stream()
                .filter(quotaUsageJoinVo -> getResourceIdByUsageType(quotaUsageJoinVo, usageType) != null)
                .collect(Collectors.groupingBy(quotaUsageJoinVo -> getResourceIdByUsageType(quotaUsageJoinVo, usageType)
                ));

        for (Map.Entry<Long, List<QuotaUsageJoinVO>> entry : quotaUsagesAggregatedByResourceId.entrySet()) {
            QuotaUsageResourceVO resource = getResourceFromIdAndType(entry.getKey(), usageType);

            QuotaStatementItemResourceResponse detail = new QuotaStatementItemResourceResponse();
            if (resource != null) {
                detail.setResourceId(resource.getUuid());
                detail.setDisplayName(resource.getName());
                detail.setRemoved(resource.isRemoved());
            } else {
                detail.setDisplayName("<untraceable>");
            }
            BigDecimal quotaUsed = entry.getValue().stream()
                    .map(QuotaUsageJoinVO::getQuotaUsed)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            List<QuotaStatementItemHistoryResponse> history = createQuotaConsumptionHistory(entry.getValue(), quotaUsed);
            detail.setQuotaUsed(quotaUsed);
            detail.setHistory(history);

            itemDetails.add(detail);
        }

        statementItem.setResources(itemDetails);
    }

    protected Long getResourceIdByUsageType(QuotaUsageJoinVO quotaUsageJoinVo, int usageType) {
        switch (usageType) {
            case QuotaTypes.NETWORK_BYTES_SENT:
            case QuotaTypes.NETWORK_BYTES_RECEIVED:
            case QuotaTypes.PRIVATE_GATEWAY_BYTES_SENT:
            case QuotaTypes.PRIVATE_GATEWAY_BYTES_RECEIVED:
                return quotaUsageJoinVo.getNetworkId();
            case QuotaTypes.NETWORK_OFFERING:
                return quotaUsageJoinVo.getOfferingId();
            default:
                return quotaUsageJoinVo.getResourceId();
        }
    }

    protected QuotaUsageResourceVO getResourceFromIdAndType(long resourceId, int usageType) {
        switch (usageType) {
            case QuotaTypes.ALLOCATED_VM:
            case QuotaTypes.RUNNING_VM:
            case QuotaTypes.BACKUP:
                VMInstanceVO vmInstance = vmInstanceDao.findByIdIncludingRemoved(resourceId);
                if (vmInstance != null) {
                    return new QuotaUsageResourceVO(vmInstance.getUuid(), vmInstance.getHostName(), vmInstance.getRemoved());
                }
                break;
            case QuotaTypes.VOLUME:
            case QuotaTypes.VOLUME_SECONDARY:
            case QuotaTypes.VM_DISK_BYTES_READ:
            case QuotaTypes.VM_DISK_BYTES_WRITE:
            case QuotaTypes.VM_DISK_IO_READ:
            case QuotaTypes.VM_DISK_IO_WRITE:
                VolumeVO volume = volumeDao.findByIdIncludingRemoved(resourceId);
                if (volume != null) {
                    return new QuotaUsageResourceVO(volume.getUuid(), volume.getName(), volume.getRemoved());
                }
                break;
            case QuotaTypes.VM_SNAPSHOT_ON_PRIMARY:
            case QuotaTypes.VM_SNAPSHOT:
            case QuotaTypes.SNAPSHOT:
                SnapshotVO snapshot = snapshotDao.findByIdIncludingRemoved(resourceId);
                if (snapshot != null) {
                    return new QuotaUsageResourceVO(snapshot.getUuid(), snapshot.getName(), snapshot.getRemoved());
                }
                break;
            case QuotaTypes.NETWORK_BYTES_SENT:
            case QuotaTypes.NETWORK_BYTES_RECEIVED:
            case QuotaTypes.PRIVATE_GATEWAY_BYTES_SENT:
            case QuotaTypes.PRIVATE_GATEWAY_BYTES_RECEIVED:
            case QuotaTypes.NETWORK:
                NetworkVO network = networkDao.findByIdIncludingRemoved(resourceId);
                if (network != null) {
                    return new QuotaUsageResourceVO(network.getUuid(), network.getName(), network.getRemoved());
                }
                break;
            case QuotaTypes.VPC:
                VpcVO vpc = vpcDao.findByIdIncludingRemoved(resourceId);
                if (vpc != null) {
                    return new QuotaUsageResourceVO(vpc.getUuid(), vpc.getName(), vpc.getRemoved());
                }
                break;
            case QuotaTypes.PRIVATE_GATEWAY:
                VpcGatewayVO gateway = vpcGatewayDao.findByIdIncludingRemoved(resourceId);
                if (gateway != null) {
                    return new QuotaUsageResourceVO(gateway.getUuid(), gateway.getIp4Address(), gateway.getRemoved());
                }
                break;
            case QuotaTypes.TEMPLATE:
            case QuotaTypes.ISO:
                VMTemplateVO vmTemplate = vmTemplateDao.findByIdIncludingRemoved(resourceId);
                if (vmTemplate != null) {
                    return new QuotaUsageResourceVO(vmTemplate.getUuid(), vmTemplate.getName(), vmTemplate.getRemoved());
                }
                break;
            case QuotaTypes.NETWORK_OFFERING:
                NetworkOfferingVO networkOffering = networkOfferingDao.findByIdIncludingRemoved(resourceId);
                if (networkOffering != null) {
                    return new QuotaUsageResourceVO(networkOffering.getUuid(), networkOffering.getName(), networkOffering.getRemoved());
                }
                break;
            case QuotaTypes.IP_ADDRESS:
                IPAddressVO ipAddress = ipAddressDao.findByIdIncludingRemoved(resourceId);
                if (ipAddress != null) {
                    return new QuotaUsageResourceVO(ipAddress.getUuid(), ipAddress.getName(), ipAddress.getRemoved());
                }
                break;
            case QuotaTypes.BUCKET:
                BucketVO bucket = bucketDao.findByIdIncludingRemoved(resourceId);
                if (bucket != null) {
                    return new QuotaUsageResourceVO(bucket.getUuid(), bucket.getName(), bucket.getRemoved());
                }
                break;
            case QuotaTypes.VPN_USERS:
                VpnUserVO vpnUser = vpnUserDao.findByIdIncludingRemoved(resourceId);
                if (vpnUser != null) {
                    return new QuotaUsageResourceVO(vpnUser.getUuid(), vpnUser.getUsername(), null);
                }
                break;
            case QuotaTypes.SECURITY_GROUP:
                SecurityGroupVO securityGroup = securityGroupDao.findByIdIncludingRemoved(resourceId);
                if (securityGroup != null) {
                    return new QuotaUsageResourceVO(securityGroup.getUuid(), securityGroup.getName(), null);
                }
                break;
            case QuotaTypes.LOAD_BALANCER_POLICY:
                LoadBalancerVO loadBalancer = loadBalancerDao.findByIdIncludingRemoved(resourceId);
                if (loadBalancer != null) {
                    return new QuotaUsageResourceVO(loadBalancer.getUuid(), loadBalancer.getName(), loadBalancer.getRemoved());
                }
                break;
            case QuotaTypes.PORT_FORWARDING_RULE:
                PortForwardingRuleVO portForwardingRule = portForwardingRulesDao.findByIdIncludingRemoved(resourceId);
                if (portForwardingRule == null) {
                    return null;
                }
                IPAddressVO source = ipAddressDao.findByIdIncludingRemoved(portForwardingRule.getSourceIpAddressId());
                Ip destination = portForwardingRule.getDestinationIpAddress();
                if (ObjectUtils.anyNull(source, destination)) {
                    return null;
                }
                String displayName = String.format("%s:%s-%s to %s:%s-%s", source.getAddress(), portForwardingRule.getSourcePortStart(),
                        portForwardingRule.getSourcePortEnd(), destination, portForwardingRule.getDestinationPortStart(),
                        portForwardingRule.getDestinationPortEnd());
                return new QuotaUsageResourceVO(portForwardingRule.getUuid(), displayName, portForwardingRule.getRemoved());
        }
        return null;
    }

    protected List<QuotaStatementItemHistoryResponse> createQuotaConsumptionHistory(List<QuotaUsageJoinVO> quotaUsage, BigDecimal quotaUsed) {
        if (quotaUsed.equals(BigDecimal.ZERO)) {
            logger.debug("Not generating Quota consumption history because the item has not consumed any Quota in the period.");
            return null;
        }

        Map<Date, QuotaStatementItemHistoryResponse> history = new HashMap<>();
        for (QuotaUsageJoinVO record : quotaUsage) {
            if (ObjectUtils.anyNull(record.getUsageItemId(), record.getQuotaUsed())) {
                continue;
            }

            QuotaStatementItemHistoryResponse item = history.computeIfAbsent(
                    record.getEndDate(),
                    key -> new QuotaStatementItemHistoryResponse()
            );
            if (item.getStartDate() == null || item.getStartDate().after(record.getStartDate())) {
                item.setStartDate(record.getStartDate());
            }
            item.setEndDate(record.getEndDate());
            item.setQuotaConsumed(item.getQuotaConsumed().add(record.getQuotaUsed()));

            history.put(record.getEndDate(), item);
        }

        return history.values().stream().sorted(Comparator.comparing(QuotaStatementItemHistoryResponse::getEndDate)).collect(Collectors.toList());
    }

    @Override
    public Pair<List<QuotaTariffVO>, Integer> listQuotaTariffPlans(final QuotaTariffListCmd cmd) {
        Date startDate = cmd.getEffectiveDate();
        Date endDate = cmd.getEndDate();
        Integer usageType = cmd.getUsageType();
        String name = cmd.getName();
        boolean listAll = cmd.isListAll();
        Long startIndex = cmd.getStartIndex();
        Long pageSize = cmd.getPageSizeVal();
        String uuid = cmd.getId();
        boolean listOnlyRemoved = cmd.isListOnlyRemoved();
        String keyword = cmd.getKeyword();

        logger.debug("Listing quota tariffs for parameters [{}].", ReflectionToStringBuilderUtils.reflectOnlySelectedFields(cmd, "effectiveDate",
                "endDate", "listAll", "name", "page", "pageSize", "usageType", "uuid", "listOnlyRemoved", "keyword"));

        return _quotaTariffDao.listQuotaTariffs(startDate, endDate, usageType, name, uuid, listAll, listOnlyRemoved, startIndex, pageSize, keyword);
    }

    @Override
    @ActionEvent(eventType = EventTypes.EVENT_QUOTA_TARIFF_UPDATE, eventDescription = "updating Quota Tariff")
    public QuotaTariffVO updateQuotaTariffPlan(QuotaTariffUpdateCmd cmd) {
        String name = cmd.getName();
        Double value = cmd.getValue();
        Date endDate = cmd.getEndDate();
        String description = cmd.getDescription();
        String activationRule = cmd.getActivationRule();
        Date now = new Date();
        Integer position = cmd.getPosition();

        warnQuotaTariffUpdateDeprecatedFields(cmd);
        jsInterpreterHelper.ensureInterpreterEnabledIfParameterProvided(ApiConstants.ACTIVATION_RULE, StringUtils.isNotBlank(activationRule));

        QuotaTariffVO currentQuotaTariff = _quotaTariffDao.findByName(name);

        if (currentQuotaTariff == null) {
            throw new InvalidParameterValueException(String.format("There is no quota tariffs with name [%s].", name));
        }

        Date currentQuotaTariffStartDate = currentQuotaTariff.getEffectiveOn();

        currentQuotaTariff.setRemoved(now);

        QuotaTariffVO newQuotaTariff = persistNewQuotaTariff(currentQuotaTariff, name, 0, currentQuotaTariffStartDate, cmd.getEntityOwnerId(), endDate, value, description,
                activationRule, position);
        _quotaTariffDao.updateQuotaTariff(currentQuotaTariff);

        CallContext.current().setEventResourceId(newQuotaTariff.getId());

        return newQuotaTariff;
    }

    protected void warnQuotaTariffUpdateDeprecatedFields(QuotaTariffUpdateCmd cmd) {
        String warnMessage = "The parameter '{}' for API 'quotaTariffUpdate' is no longer needed and it will be removed in future releases.";

        if (cmd.getStartDate() != null) {
            logger.warn(warnMessage, "startdate");
        }

        if (cmd.getUsageType() != null) {
            logger.warn(warnMessage, "usagetype");
        }
    }

    protected QuotaTariffVO persistNewQuotaTariff(QuotaTariffVO currentQuotaTariff, String name, int usageType, Date startDate, Long entityOwnerId, Date endDate, Double value,
            String description, String activationRule, Integer position) {

        QuotaTariffVO newQuotaTariff = getNewQuotaTariffObject(currentQuotaTariff, name, usageType);

        newQuotaTariff.setEffectiveOn(startDate);
        newQuotaTariff.setUpdatedOn(startDate);
        newQuotaTariff.setUpdatedBy(entityOwnerId);

        validateEndDateOnCreatingNewQuotaTariff(newQuotaTariff, startDate, endDate);
        validateValueOnCreatingNewQuotaTariff(newQuotaTariff, value);
        validateStringsOnCreatingNewQuotaTariff(newQuotaTariff::setDescription, description);
        validateStringsOnCreatingNewQuotaTariff(newQuotaTariff::setActivationRule, activationRule);
        validatePositionOnCreatingNewQuotaTariff(newQuotaTariff, position);

        _quotaTariffDao.addQuotaTariff(newQuotaTariff);
        return newQuotaTariff;
    }

    protected QuotaTariffVO getNewQuotaTariffObject(QuotaTariffVO currentQuotaTariff, String name, int usageType) {
        if (currentQuotaTariff != null) {
            return new QuotaTariffVO(currentQuotaTariff);
        }

        QuotaTariffVO newQuotaTariff = new QuotaTariffVO();

        if (!newQuotaTariff.setUsageTypeData(usageType)) {
            throw new InvalidParameterValueException(String.format("There is no usage type with value [%s].", usageType));
        }

        newQuotaTariff.setName(name);
        return newQuotaTariff;
    }

    protected void validatePositionOnCreatingNewQuotaTariff(QuotaTariffVO newQuotaTariff, Integer position) {
        if (position != null) {
            newQuotaTariff.setPosition(position);
        }
    }


    protected void validateStringsOnCreatingNewQuotaTariff(Consumer<String> method, String value){
        if (value != null) {
            method.accept(value.isBlank() ? null : value);
        }
    }

    protected void validateValueOnCreatingNewQuotaTariff(QuotaTariffVO newQuotaTariff, Double value) {
        if (value != null) {
            newQuotaTariff.setCurrencyValue(BigDecimal.valueOf(value));
        }
    }

    protected void validateEndDateOnCreatingNewQuotaTariff(QuotaTariffVO newQuotaTariff, Date startDate, Date endDate) {
        if (endDate == null) {
            return;
        }

        if (endDate.compareTo(startDate) < 0) {
            throw new InvalidParameterValueException(String.format("The quota tariff's end date [%s] cannot be less than the start date [%s].",
                    endDate, startDate));
        }

        Date now = new Date();
        if (endDate.compareTo(now) < 0) {
            throw new InvalidParameterValueException(String.format("The quota tariff's end date [%s] cannot be less than now [%s].",
                    endDate, now));
        }

        newQuotaTariff.setEndDate(endDate);
    }

    @Override
    public QuotaCreditsResponse addQuotaCredits(QuotaCreditsCmd cmd) {
        Double value = cmd.getValue();
        if (value == null) {
            throw new InvalidParameterValueException("Please specify a valid amount of credits.");
        }

        Long accountId = _accountMgr.finalizeAccountId(cmd.getAccountId(), cmd.getAccountName(), cmd.getDomainId(), cmd.getProjectId());
        AccountVO account = _accountDao.findById(accountId);
        Long domainId = account.getDomainId();

        Date depositedOn = new Date();
        boolean lockAccountEnforcement = "true".equalsIgnoreCase(QuotaConfig.QuotaEnableEnforcement.value());

        QuotaCreditsVO result;
        try (TransactionLegacy ignored = TransactionLegacy.open(TransactionLegacy.USAGE_DB)) {
            QuotaBalanceVO qb = _quotaBalanceDao.findLaterBalanceEntry(accountId, domainId, depositedOn);
            if (qb != null) {
                throw new InvalidParameterValueException(String.format("Incorrect deposit date [%s], as there are balance entries after this date.",
                        depositedOn));
            }
            result = persistQuotaCredits(cmd, value, depositedOn, account, lockAccountEnforcement);
        } finally {
            // Swap back to cloud
            TransactionLegacy.open(TransactionLegacy.CLOUD_DB).close();
        }

        UserVO creditor = getCreditorForQuotaCredits(result);
        return createQuotaCreditsResponse(result, creditor);
    }

    protected QuotaCreditsVO persistQuotaCredits(QuotaCreditsCmd cmd, Double value, Date depositedOn, AccountVO account, boolean lockAccountEnforcement) {
        Long accountId = account.getId();
        Long domainId = account.getDomainId();
        long callingUserId = CallContext.current().getCallingUserId();
        QuotaCreditsVO credits = new QuotaCreditsVO(accountId, domainId, new BigDecimal(value), callingUserId);
        credits.setUpdatedOn(depositedOn);
        QuotaCreditsVO result = quotaCreditsDao.saveCredits(credits);

        BigDecimal currentAccountBalance = _quotaBalanceDao.getLastQuotaBalance(accountId, domainId);
        logger.debug("Depositing [{}] credits on adjusted date [{}]; current balance is [{}].", value,
                DateUtil.displayDateInTimezone(QuotaManagerImpl.getUsageAggregationTimeZone(), depositedOn), currentAccountBalance);
        _quotaService.saveQuotaAccount(account, currentAccountBalance, depositedOn);

        Boolean enforceQuota = cmd.getQuotaEnforce();
        if (enforceQuota != null) {
            _quotaService.setLockAccount(accountId, enforceQuota);
        }

        Double minBalance = cmd.getMinBalance();
        if (minBalance != null) {
            _quotaService.setMinBalance(accountId, minBalance);
        }

        if (lockAccountEnforcement) {
            // Need to open a transaction for the cloud data base, and then swap back to cloud_usage
            try (TransactionLegacy ignored = TransactionLegacy.open(TransactionLegacy.CLOUD_DB)) {
                lockOrUnlockAccountIfRequired(currentAccountBalance, account, enforceQuota);
            } finally {
                TransactionLegacy.open(TransactionLegacy.USAGE_DB).close();
            }
        }

        return result;
    }

    protected void lockOrUnlockAccountIfRequired(BigDecimal currentAccountBalance, AccountVO account, Boolean enforceQuota) {
        Long accountId = account.getId();
        Long domainId = account.getDomainId();
        String accountName = account.getAccountName();

        if (currentAccountBalance.compareTo(BigDecimal.ZERO) >= 0) {
            if (account.getState() == Account.State.LOCKED) {
                logger.info("Unlocking Account [{}] due to positive balance.", accountName);
                _accountMgr.enableAccount(accountName, domainId, accountId);
            }
            return;
        }

        if (Boolean.TRUE.equals(enforceQuota) && account.getState() == Account.State.ENABLED && _quotaManager.isLockable(account)) {
            logger.info("Locking Account [{}] due to negative balance.", accountName);
            _accountMgr.lockAccount(accountName, domainId, accountId);
        }
    }

    private QuotaEmailTemplateResponse createQuotaEmailResponse(QuotaEmailTemplatesVO template) {
        QuotaEmailTemplateResponse response = new QuotaEmailTemplateResponse();
        response.setTemplateType(template.getTemplateName());
        response.setTemplateSubject(template.getTemplateSubject());
        response.setTemplateText(template.getTemplateBody());
        response.setLocale(template.getLocale());
        response.setLastUpdatedOn(template.getLastUpdated());
        return response;
    }

    @Override
    public List<QuotaEmailTemplateResponse> listQuotaEmailTemplates(QuotaEmailTemplateListCmd cmd) {
        final String templateName = cmd.getTemplateName();
        List<QuotaEmailTemplatesVO> templates = _quotaEmailTemplateDao.listAllQuotaEmailTemplates(templateName);
        final List<QuotaEmailTemplateResponse> responses = new ArrayList<QuotaEmailTemplateResponse>();
        for (final QuotaEmailTemplatesVO template : templates) {
            responses.add(createQuotaEmailResponse(template));
        }
        return responses;
    }

    @Override
    public boolean updateQuotaEmailTemplate(QuotaEmailTemplateUpdateCmd cmd) {
        final String templateName = cmd.getTemplateName();
        final String templateSubject = cmd.getTemplateSubject();
        final String templateBody = cmd.getTemplateBody();
        final String locale = cmd.getLocale();

        final List<QuotaEmailTemplatesVO> templates = _quotaEmailTemplateDao.listAllQuotaEmailTemplates(templateName);
        if (templates.size() == 1) {
            final QuotaEmailTemplatesVO template = templates.get(0);
            template.setTemplateSubject(templateSubject);
            template.setTemplateBody(templateBody);
            if (locale != null) {
                template.setLocale(locale);
            }
            return _quotaEmailTemplateDao.updateQuotaEmailTemplate(template);
        }
        return false;
    }

    @Override
    public Date startOfNextDay(Date date) {
        LocalDate localDate = date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        return createDateAtTheStartOfNextDay(localDate);
    }

    @Override
    public Date startOfNextDay() {
        LocalDate localDate = LocalDate.now();
        return createDateAtTheStartOfNextDay(localDate);
    }

    private Date createDateAtTheStartOfNextDay(LocalDate localDate) {
        LocalDate nextDayLocalDate = localDate.plusDays(1);
        return Date.from(nextDayLocalDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant());
    }

    @Override
    @ActionEvent(eventType = EventTypes.EVENT_QUOTA_TARIFF_CREATE, eventDescription = "creating Quota Tariff")
    public QuotaTariffVO createQuotaTariff(QuotaTariffCreateCmd cmd) {
        String name = cmd.getName();
        int usageType = cmd.getUsageType();
        Date startDate = cmd.getStartDate();
        Date now = new Date();
        startDate = startDate == null ? now : startDate;
        Date endDate = cmd.getEndDate();
        Double value = cmd.getValue();
        String description = cmd.getDescription();
        String activationRule = cmd.getActivationRule();
        Integer position = ObjectUtils.defaultIfNull(cmd.getPosition(), 1);

        jsInterpreterHelper.ensureInterpreterEnabledIfParameterProvided(ApiConstants.ACTIVATION_RULE, StringUtils.isNotBlank(activationRule));

        QuotaTariffVO currentQuotaTariff = _quotaTariffDao.findByName(name);

        if (currentQuotaTariff != null) {
            throw new InvalidParameterValueException(String.format("A quota tariff with name [%s] already exist.", name));
        }

        if (startDate.compareTo(now) < 0) {
            throw new InvalidParameterValueException(String.format("The value passed as Quota tariff's start date is in the past: [%s]. " +
                    "Please, inform a date in the future or do not pass the parameter to use the current date and time.", startDate));
        }

        QuotaTariffVO newQuotaTariff = persistNewQuotaTariff(null, name, usageType, startDate, cmd.getEntityOwnerId(), endDate, value, description, activationRule, position);

        CallContext.current().setEventResourceId(newQuotaTariff.getId());

        return newQuotaTariff;
    }

    @ActionEvent(eventType = EventTypes.EVENT_QUOTA_TARIFF_DELETE, eventDescription = "removing Quota Tariff")
    public boolean deleteQuotaTariff(String quotaTariffUuid) {
        QuotaTariffVO quotaTariff = _quotaTariffDao.findByUuid(quotaTariffUuid);

        if (quotaTariff == null) {
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, "Quota tariff with the provided UUID does not exist.");
        }

        quotaTariff.setRemoved(new Date());
        CallContext.current().setEventResourceId(quotaTariff.getId());
        return _quotaTariffDao.updateQuotaTariff(quotaTariff);
    }

    @Override
    public List<QuotaPresetVariablesItemResponse> listQuotaPresetVariables(QuotaPresetVariablesListCmd cmd) {
        List<QuotaPresetVariablesItemResponse> response;
        List<Pair<String, String>> variables = new ArrayList<>();

        QuotaTypes quotaType = cmd.getQuotaType();
        addAllPresetVariables(PresetVariables.class, quotaType, variables, null);
        response = createQuotaPresetVariablesResponse(variables);

        return response;
    }

    /**
     * Adds all preset variables for the given quota type. It recursively finds all presets variables for the given {@link Class} and puts it in a {@link List}. Each item in the
     * list is a {@link Pair} that consists of the variable name and its description.
     *
     * @param clazz used to find the non-transient fields. If it is equal to the {@link Value} class, then it only gets the declared fields, otherwise, it gets all fields,
     *              including its parent's fields.
     * @param quotaType used to check if the field supports the quota resource type. It uses the annotation method {@link PresetVariableDefinition#supportedTypes()} for this
     *                  verification.
     * @param variables the {@link List} which contains the {@link Pair} of the preset variable and its description.
     * @param recursiveVariableName {@link String} used for recursively building the preset variable string.
     */
    public void addAllPresetVariables(Class<?> clazz, QuotaTypes quotaType, List<Pair<String, String>> variables, String recursiveVariableName) {
        Field[] allFields = Value.class.equals(clazz) ? clazz.getDeclaredFields() : FieldUtils.getAllFields(clazz);
        List<Field> fieldsNonTransients = Arrays.stream(allFields).filter(field -> !Modifier.isTransient(field.getModifiers())).collect(Collectors.toList());
        for (Field field : fieldsNonTransients) {
            PresetVariableDefinition presetVariableDefinitionAnnotation = field.getAnnotation(PresetVariableDefinition.class);
            Class<?> fieldClass = getClassOfField(field);
            String presetVariableName = field.getName();

            if (presetVariableDefinitionAnnotation == null) {
                continue;
            }

            if (StringUtils.isNotEmpty(recursiveVariableName)) {
                presetVariableName = String.format("%s.%s", recursiveVariableName, field.getName());
            }
            filterSupportedTypes(variables, quotaType, presetVariableDefinitionAnnotation, fieldClass, presetVariableName);
        }
    }

    /**
     * Returns the class of the {@link Field} depending on its type. This method is required for retrieving the Class of Generic Types, i.e. {@link List}.
     */
    protected Class<?> getClassOfField(Field field){
        if (field.getGenericType() instanceof ParameterizedType) {
            ParameterizedType genericType = (ParameterizedType) field.getGenericType();
            return (Class<?>) genericType.getActualTypeArguments()[0];
        }

        return field.getType();
    }

    /**
     * Checks if the {@link PresetVariableDefinition} supports the given {@link QuotaTypes}. If it supports it, it adds the preset variable to the {@link List} recursively
     * if it is from the one of the classes in the {@link QuotaResponseBuilderImpl#assignableClasses} array or directly if not.
     *
     * @param variables {@link List} of the {@link Pair} of the preset variable and its description.
     * @param quotaType the given {@link QuotaTypes} to filter.
     * @param presetVariableDefinitionAnnotation used to check if the quotaType is supported.
     * @param fieldClass class of the field used to verify if it is from the {@link GenericPresetVariable} or {@link ComputingResources} classes. If it is, then it calls
     *                   {@link QuotaResponseBuilderImpl#addAllPresetVariables(Class, QuotaTypes, List, String)} to add the preset variable. Otherwise, the {@link Pair} is
     *                   added directly to the variables {@link List}.
     * @param presetVariableName {@link String} that contains the recursive created preset variable name.
     */
    public void filterSupportedTypes(List<Pair<String, String>> variables, QuotaTypes quotaType, PresetVariableDefinition presetVariableDefinitionAnnotation, Class<?> fieldClass,
                                     String presetVariableName) {
        if (quotaType != null && Arrays.stream(presetVariableDefinitionAnnotation.supportedTypes()).noneMatch(supportedType ->
                supportedType == quotaType.getQuotaType() || supportedType == 0)) {
            return;
        }

        String presetVariableDescription = presetVariableDefinitionAnnotation.description();

        Pair<String, String> pair = new Pair<>(presetVariableName, presetVariableDescription);
        variables.add(pair);

        if (isRecursivePresetVariable(fieldClass)) {
            addAllPresetVariables(fieldClass, quotaType, variables, presetVariableName);
        }
    }

    /**
     * Returns true if the {@link Class} of the {@link Field} is from one of the classes in the array {@link QuotaResponseBuilderImpl#assignableClasses}, i.e., it is a recursive
     * {@link PresetVariables}, returns false otherwise.
     */
    private boolean isRecursivePresetVariable(Class<?> fieldClass) {
        for (Class<?> clazz : assignableClasses) {
            if (clazz.isAssignableFrom(fieldClass)) {
                return true;
            }
        }
        return false;
    }

    public List<QuotaPresetVariablesItemResponse> createQuotaPresetVariablesResponse(List<Pair<String, String>> variables) {
        final List<QuotaPresetVariablesItemResponse> responses = new ArrayList<>();

        for (Pair<String, String> variable : variables) {
            responses.add(createPresetVariablesItemResponse(variable));
        }

        return responses;
    }

    public QuotaPresetVariablesItemResponse createPresetVariablesItemResponse(Pair<String, String> variable) {
        QuotaPresetVariablesItemResponse response = new QuotaPresetVariablesItemResponse();
        response.setVariable(variable.first());
        response.setDescription(variable.second());
        return response;
    }

    @Override
    public Pair<QuotaEmailConfigurationVO, Double> configureQuotaEmail(QuotaConfigureEmailCmd cmd) {
        validateQuotaConfigureEmailCmdParameters(cmd);

        Double minBalance = cmd.getMinBalance();

        if (minBalance != null) {
            _quotaService.setMinBalance(cmd.getAccountId(), cmd.getMinBalance());
        }

        QuotaEmailConfigurationVO configurationVO = getQuotaEmailConfigurationVo(cmd);
        return new Pair<>(configurationVO, minBalance);
    }

    protected QuotaEmailConfigurationVO getQuotaEmailConfigurationVo(QuotaConfigureEmailCmd cmd) {
        if (cmd.getTemplateName() == null) {
            return null;
        }

        List<QuotaEmailTemplatesVO> templateVO = _quotaEmailTemplateDao.listAllQuotaEmailTemplates(cmd.getTemplateName());
        if (templateVO.isEmpty()) {
            throw new InvalidParameterValueException(String.format("Could not find template with name [%s].", cmd.getTemplateName()));
        }
        long templateId = templateVO.get(0).getId();
        QuotaEmailConfigurationVO configurationVO = quotaEmailConfigurationDao.findByAccountIdAndEmailTemplateId(cmd.getAccountId(), templateId);

        if (configurationVO == null) {
            configurationVO = new QuotaEmailConfigurationVO(cmd.getAccountId(), templateId, cmd.getEnable());
            quotaEmailConfigurationDao.persistQuotaEmailConfiguration(configurationVO);
            return configurationVO;
        }

        configurationVO.setEnabled(cmd.getEnable());
        return quotaEmailConfigurationDao.updateQuotaEmailConfiguration(configurationVO);
    }

    protected void validateQuotaConfigureEmailCmdParameters(QuotaConfigureEmailCmd cmd) {
        if (quotaAccountDao.findByIdQuotaAccount(cmd.getAccountId()) == null) {
            throw new InvalidParameterValueException("You must have the quota enabled for this account to configure quota emails.");
        }

        if (cmd.getTemplateName() == null && cmd.getMinBalance() == null) {
            throw new InvalidParameterValueException("You should inform at least the 'minbalance' or both the 'templatename' and 'enable' parameters.");
        }

        if ((cmd.getTemplateName() != null && cmd.getEnable() == null) || (cmd.getTemplateName() == null && cmd.getEnable() != null)) {
            throw new InvalidParameterValueException("Parameter 'enable' must be informed along with 'templatename'.");
        }
    }

    public QuotaConfigureEmailResponse createQuotaConfigureEmailResponse(QuotaEmailConfigurationVO quotaEmailConfigurationVO, Double minBalance, long accountId) {
        QuotaConfigureEmailResponse quotaConfigureEmailResponse = new QuotaConfigureEmailResponse();

        Account account = _accountDao.findByIdIncludingRemoved(accountId);
        if (quotaEmailConfigurationVO != null) {
            QuotaEmailTemplatesVO templateVO = _quotaEmailTemplateDao.findById(quotaEmailConfigurationVO.getEmailTemplateId());

            quotaConfigureEmailResponse.setAccountId(account.getUuid());
            quotaConfigureEmailResponse.setTemplateName(templateVO.getTemplateName());
            quotaConfigureEmailResponse.setEnabled(quotaEmailConfigurationVO.isEnabled());
        }

        quotaConfigureEmailResponse.setMinBalance(minBalance);

        return quotaConfigureEmailResponse;
    }

    @Override
    public List<QuotaConfigureEmailResponse> listEmailConfiguration(long accountId) {
        List<QuotaEmailConfigurationVO> emailConfigurationVOList = quotaEmailConfigurationDao.listByAccount(accountId);
        Account account = _accountDao.findById(accountId);
        QuotaAccountVO quotaAccountVO = quotaAccountDao.findByIdQuotaAccount(accountId);

        List<QuotaConfigureEmailResponse> quotaConfigureEmailResponseList = new ArrayList<>();
        for (QuotaEmailConfigurationVO quotaEmailConfigurationVO : emailConfigurationVOList) {
            quotaConfigureEmailResponseList.add(createQuotaConfigureEmailResponse(quotaEmailConfigurationVO, account, quotaAccountVO));
        }

        return quotaConfigureEmailResponseList;
    }

    protected QuotaConfigureEmailResponse createQuotaConfigureEmailResponse(QuotaEmailConfigurationVO quotaEmailConfigurationVO, Account account, QuotaAccountVO quotaAccountVO) {
        QuotaConfigureEmailResponse quotaConfigureEmailResponse = new QuotaConfigureEmailResponse();

        QuotaEmailTemplatesVO templateVO = _quotaEmailTemplateDao.findById(quotaEmailConfigurationVO.getEmailTemplateId());

        quotaConfigureEmailResponse.setAccountId(account.getUuid());
        quotaConfigureEmailResponse.setTemplateName(templateVO.getTemplateName());
        quotaConfigureEmailResponse.setEnabled(quotaEmailConfigurationVO.isEnabled());

        quotaConfigureEmailResponse.setMinBalance(quotaAccountVO.getQuotaMinBalance().doubleValue());

        return quotaConfigureEmailResponse;
    }

    @Override
    public Pair<List<QuotaCreditsResponse>, Integer> createQuotaCreditsListResponse(QuotaCreditsListCmd cmd) {
        List<QuotaCreditsVO> credits = getCreditsForQuotaCreditsList(cmd);

        List<QuotaCreditsResponse> creditResponses = new ArrayList<>();
        Map<Long, UserVO> userMap = new HashMap<>();

        for (QuotaCreditsVO credit : credits) {
            UserVO creditor = getCreditorForQuotaCreditsList(credit, userMap);
            QuotaCreditsResponse response = createQuotaCreditsResponse(credit, creditor);
            creditResponses.add(response);
        }

        return new Pair<>(creditResponses, creditResponses.size());
    }

    protected List<QuotaCreditsVO> getCreditsForQuotaCreditsList(QuotaCreditsListCmd cmd) {
        Long accountId = getAccountIdForQuotaStatement(cmd.getEntityOwnerId(), null);
        Pair<Long, List<Long>> baseDomainAndFilteredDomains = getDomainIdsForQuotaStatement(accountId, cmd.getDomainId(), cmd.isRecursive());
        Date startDate = cmd.getStartDate();
        Date endDate = cmd.getEndDate();

        if (startDate.after(endDate)) {
            throw new InvalidParameterValueException("The start date must be before the end date.");
        }

        return quotaCreditsDao.findCredits(accountId, baseDomainAndFilteredDomains.second(), startDate, endDate);
    }

    /**
     * Returns the creditor user of a <code>QuotaCreditsVO</code>. If <code>userMap</code> contains the user, returns the
     * user from the map; otherwise, obtains the user from the database and adds it to the map.
     */
    protected UserVO getCreditorForQuotaCreditsList(QuotaCreditsVO credit, Map<Long, UserVO> userMap) {
        Long creditorUserId = credit.getUpdatedBy();

        UserVO userVo = userMap.get(creditorUserId);
        if (userVo != null) {
            return userVo;
        }

        userVo = getCreditorForQuotaCredits(credit);
        userMap.put(creditorUserId, userVo);
        return userVo;
    }

    /**
     * Returns the creditor user of a <code>QuotaCreditsVO</code> by obtaining it from the database.
     */
    protected UserVO getCreditorForQuotaCredits(QuotaCreditsVO credit) {
        Long creditorUserId = credit.getUpdatedBy();
        UserVO userVo = _userDao.findByIdIncludingRemoved(creditorUserId);
        if (userVo == null) {
            logger.error("Could not find creditor user with ID [{}] for credit [{}].", creditorUserId, credit.toString());
            throw new CloudRuntimeException("Could not find creditor user.");
        }
        return userVo;
    }

    protected QuotaCreditsResponse createQuotaCreditsResponse(QuotaCreditsVO credit, UserVO creditor) {
        QuotaCreditsResponse response = new QuotaCreditsResponse();

        if (credit != null) {
            response.setCredit(credit.getCredit());
            response.setCreditedOn(credit.getUpdatedOn());
            response.setCurrency(QuotaConfig.QuotaCurrencySymbol.value());
        }
        if (creditor != null) {
            response.setCreditorUserId(creditor.getUuid());
            response.setCreditorUsername(creditor.getUsername());
        }
        response.setObjectName("credit");
        return response;
    }

    @Override
    public QuotaValidateActivationRuleResponse validateActivationRule(QuotaValidateActivationRuleCmd cmd) {
        String message;
        String activationRule = cmd.getActivationRule();
        QuotaTypes quotaType = cmd.getQuotaType();
        String quotaName = quotaType.getQuotaName();
        List<Pair<String, String>> usageTypeVariablesAndDescriptions = new ArrayList<>();

        addAllPresetVariables(PresetVariables.class, quotaType, usageTypeVariablesAndDescriptions, null);
        List<String> usageTypeVariables = usageTypeVariablesAndDescriptions.stream().map(Pair::first).collect(Collectors.toList());

        try (JsInterpreter jsInterpreter = new JsInterpreter(QuotaConfig.QuotaActivationRuleTimeout.value(), QuotaConfig.QuotaActivationRuleTimeout.key())) {
            Map<String, String> newVariables = injectUsageTypeVariables(jsInterpreter, usageTypeVariables);
            String scriptToExecute = jsInterpreterHelper.replaceScriptVariables(activationRule, newVariables);
            jsInterpreter.executeScript(String.format("new Function(\"%s\")", scriptToExecute.replaceAll("\n", "")));
        } catch (IOException | CloudRuntimeException e) {
            logger.error("Unable to execute activation rule due to: [{}].", e.getMessage(), e);
            message = "Error while executing activation rule. Check if there are no syntax errors and all variables are compatible with the given usage type.";
            return createValidateActivationRuleResponse(activationRule, quotaName, false, message);
        }

        Set<String> scriptVariables = jsInterpreterHelper.getScriptVariables(activationRule);
        if (isScriptVariablesValid(scriptVariables, usageTypeVariables)) {
            message = "The script has no syntax errors and all variables are compatible with the given usage type.";
            return createValidateActivationRuleResponse(activationRule, quotaName, true, message);
        }

        message = "Found variables that are not compatible with the given usage type.";
        return createValidateActivationRuleResponse(activationRule, quotaName, false, message);
    }

    @Override
    public QuotaResourceStatementResponse createQuotaResourceStatement(QuotaResourceStatementCmd cmd) {
        String resourceUuid = cmd.getId();
        Integer usageType = cmd.getUsageType();
        Date startDate = cmd.getStartDate();
        Date endDate = cmd.getEndDate();

        if (startDate.after(endDate)) {
            throw new InvalidParameterValueException(String.format("The start date [%s] must be before the end date [%s].", startDate, endDate));
        }

        InternalIdentity resource = retrieveResource(resourceUuid, usageType);
        if (resource == null) {
            logger.error("Could not find resource [{}] of type [{}]. Returning an empty list.", resourceUuid, usageType);
            return createQuotaResourceStatementResponse(resourceUuid, usageType,  new ArrayList<>(), new BigDecimal(0));
        }

        long id = resource.getId();

        Long currentOwnerId = null;
        if (resource instanceof ControlledEntity) {
            currentOwnerId = ((ControlledEntity) resource).getAccountId();
        }
        Long accountId = getAccountIdForQuotaStatement(cmd.getEntityOwnerId(), currentOwnerId);
        Pair<Long, List<Long>> baseDomainAndFilteredDomains = getDomainIdsForQuotaStatement(accountId, cmd.getDomainId(), cmd.isRecursive());

        Long resourceId = null;
        Long networkId = null;
        Long offeringId = null;

        switch (usageType) {
            case UsageTypes.NETWORK_OFFERING:
            case UsageTypes.BACKUP:
                offeringId = id;
                break;
            case UsageTypes.NETWORK_BYTES_RECEIVED:
            case UsageTypes.NETWORK_BYTES_SENT:
            case UsageTypes.PRIVATE_GATEWAY_BYTES_RECEIVED:
            case UsageTypes.PRIVATE_GATEWAY_BYTES_SENT:
                networkId = id;
                break;
            default:
                resourceId = id;
        }

        logger.debug("Attempting to find quota usages with parameters usage type [{}], usage id [{}], network id [{}], offering id [{}], and between [{}] and [{}].",
                usageType, resourceId, networkId, offeringId, startDate, endDate);

        List<QuotaUsageJoinVO> quotaUsageJoinList = quotaUsageJoinDao.findQuotaUsage(accountId, baseDomainAndFilteredDomains.second(), usageType, resourceId, networkId, offeringId, startDate, endDate, null);

        logger.debug("Found [{}] quota usages using as parameter usage type [{}], usage id [{}], network id [{}], offering id [{}], and between [{}] and [{}].",
                quotaUsageJoinList.size(), usageType, resourceId, networkId, offeringId, startDate, endDate);

        List<QuotaResourceStatementItemResponse> quotaResourceStatementItemResponseList = new ArrayList<>();
        BigDecimal totalQuotaUsed = new BigDecimal(0);
        List<QuotaTariffVO> quotaTariffs = _quotaTariffDao.listQuotaTariffs(null, null, usageType, null, null, true, null, null).first();

        for (QuotaUsageJoinVO quotaUsageJoin : quotaUsageJoinList) {
            Account account = _accountMgr.getAccount(quotaUsageJoin.getAccountId());
            String accountUuid = account.getUuid();

            List<QuotaTariffUsageVO> quotaTariffUsageList = quotaTariffUsageDao.listQuotaTariffUsages(quotaUsageJoin.getId());
            logger.debug("Found [{}] quota tariff usages associated to the quota usage [{}] of resource [{}] and type [{}] between [{}] and [{}].",
                    quotaTariffUsageList.size(), quotaUsageJoin, resourceUuid, usageType, startDate, endDate);
            for (QuotaTariffUsageVO quotaTariffUsage: quotaTariffUsageList) {
                quotaResourceStatementItemResponseList.add(createQuotaResourceStatementItemResponse(quotaTariffUsage, quotaTariffs, quotaUsageJoin.getStartDate(),
                        quotaUsageJoin.getEndDate(), accountUuid));
                totalQuotaUsed = totalQuotaUsed.add(quotaTariffUsage.getQuotaUsed());
            }
        }
        logger.debug("The total quota used of type [{}] between [{}] and [{}] for the resource [{}] was [{}].", usageType, startDate, endDate, resourceUuid, totalQuotaUsed);

        return createQuotaResourceStatementResponse(resourceUuid, usageType, quotaResourceStatementItemResponseList, totalQuotaUsed);
    }

    /**
     * Determines the appropriate Account ID to use for Quota statement-related operations while ensuring correct permissions.
     *
     * @param providedAccountId the ID of the Account provided to the command.
     * @param fallbackAccountId the ID of a fallback Account to use for User Accounts if no specific Account ID was provided.
     *                          If null, then we fallback to the User Account itself.
     * @return the account ID to be used for the Quota statement, or null if no specific Account limitation is required.
     */
    protected Long getAccountIdForQuotaStatement(long providedAccountId, Long fallbackAccountId) {
        Account caller = CallContext.current().getCallingAccount();

        if (providedAccountId != -1L) {
            Account account = _accountDao.findByIdIncludingRemoved(providedAccountId);
            _accountMgr.checkAccess(caller, null, false, account);
            logger.debug("Limiting the Quota resource statement for the provided Account [{}].", providedAccountId);
            return providedAccountId;
        }

        Account.Type callerType = caller.getType();
        if (Account.Type.ADMIN.equals(callerType) || Account.Type.DOMAIN_ADMIN.equals(callerType)) {
            logger.debug("Not limiting the Quota resource statement for a specific Account, as no specific Account was provided and the caller is either an admin or domain admin.");
            return null;
        }

        if (fallbackAccountId != null) {
            Account fallbackAccount = _accountDao.findByIdIncludingRemoved(fallbackAccountId);
            _accountMgr.checkAccess(caller, null, false, fallbackAccount);
            logger.debug("Limiting the Quota statement for the fallback Account [{}], as no specific Account was provided.", fallbackAccountId);
            return fallbackAccountId;
        }

        logger.debug("Limiting the Quota resource statement for the calling account, as no specific Account was provided and no fallback account was provided.");
        return caller.getAccountId();
    }

    /**
     * Determines the Domains for which a Quota statement should be generated while ensuring correct permissions.
     *
     * @param finalAccountId the Account ID determined via <code>org.apache.cloudstack.api.response.QuotaResponseBuilderImpl#getAccountIdForQuotaStatement(long, java.lang.Long)</code>.
     * @param providedDomainId the Domain ID provided to the command.
     * @param isRecursive the recursion flag provided to the command.
     * @return A pair containing:
     *         - The base Domain's ID as the first element. This can be null if we are not limiting by Domain.
     *         - A list containing the base Domain's ID and optionally its children if
     *           the recursion flag is true. Also nullable.
     */
    protected Pair<Long, List<Long>> getDomainIdsForQuotaStatement(Long finalAccountId, Long providedDomainId, boolean isRecursive) {
        if (finalAccountId != null) {
            // Access to the provided account has already been validated
            logger.debug("Not limiting the Quota statement for a specific Domain, as we are already limiting by Account.");
            return new Pair<>(null, null);
        }

        // User accounts will have already been limited to themselves
        Account caller = CallContext.current().getCallingAccount();
        Long domainId = providedDomainId;

        if (domainId != null) {
            Domain domain = domainDao.findByIdIncludingRemoved(domainId);
            _accountMgr.checkAccess(caller, domain);
            logger.debug("Limiting the Quota statement for the provided Domain [{}].", domainId);
        } else {
            domainId = caller.getDomainId();
            logger.debug("Limiting the Quota statement for the caller's Domain [{}], as no 'domainid' was provided.", domainId);
        }

        if (isRecursive) {
            logger.debug("Allowing the Quota statement for the Domain's children, as the 'isrecursive' parameter was provided.");
            return new Pair<>(domainId, domainDao.getDomainAndChildrenIds(domainId));
        }

        return new Pair<>(domainId, List.of(domainId));
    }

    protected InternalIdentity retrieveResource(String resourceUuid, Integer usageType) {
        Class<?> clazz = QuotaTypes.getClazz(usageType);
        if (clazz == null) {
            throw new InvalidParameterValueException(String.format("Invalid usage type [%s] provided.", usageType));
        }

        logger.debug("Attempting to find a resource with ID [{}] and of type [{}].", resourceUuid, usageType);
        Object object = entityMgr.findByUuidIncludingRemoved(clazz, resourceUuid);
        if (object == null) {
            return null;
        }
        return (InternalIdentity) object;
    }

    protected QuotaResourceStatementItemResponse createQuotaResourceStatementItemResponse(QuotaTariffUsageVO quotaTariffUsage, List<QuotaTariffVO> quotaTariffs,
                                                                                          Date startDate, Date endDate, String accountUuid) {
        logger.trace("Creating quota resource statement item associated to quota tariff usage [{}].", quotaTariffUsage);
        QuotaResourceStatementItemResponse quotaResourceStatementItemResponse = new QuotaResourceStatementItemResponse();

        QuotaTariffVO quotaTariff = quotaTariffs.stream().filter(quotaTariffVO -> quotaTariffUsage.getTariffId().equals(quotaTariffVO.getId())).findAny().orElse(null);

        quotaResourceStatementItemResponse.setQuotaUsed(quotaTariffUsage.getQuotaUsed());
        quotaResourceStatementItemResponse.setStartDate(startDate);
        quotaResourceStatementItemResponse.setEndDate(endDate);
        quotaResourceStatementItemResponse.setAccountId(accountUuid);
        if (quotaTariff != null) {
            logger.trace("Quota usage details item will be associated to the quota tariff [{}].", quotaTariff);
            quotaResourceStatementItemResponse.setTariffId(quotaTariff.getUuid());
            quotaResourceStatementItemResponse.setTariffName(quotaTariff.getName());
        }

        return quotaResourceStatementItemResponse;
    }

    protected QuotaResourceStatementResponse createQuotaResourceStatementResponse(String resourceUuid, Integer usageType,
                                                                                  List<QuotaResourceStatementItemResponse> quotaUsageDetailsItems, BigDecimal totalQuotaUsed) {
        logger.trace("Creating quota usage details list response associated to the resource of  UUID [{}], with an usage type of [{}], [{}] quota" +
                " usage details items, and a total quota used of [{}].", resourceUuid, usageType, quotaUsageDetailsItems.size(), totalQuotaUsed);
        QuotaResourceStatementResponse quotaResourceStatementResponse = new QuotaResourceStatementResponse();

        QuotaTypes quotaType = QuotaTypes.getQuotaType(usageType);
        quotaResourceStatementResponse.setUsageName(quotaType.getQuotaName());
        quotaResourceStatementResponse.setUnit(quotaType.getQuotaUnit());

        quotaResourceStatementResponse.setQuotaUsageDetails(quotaUsageDetailsItems);
        quotaResourceStatementResponse.setTotalQuotaUsed(totalQuotaUsed);

        return quotaResourceStatementResponse;
    }

    /**
     * Checks whether script variables are compatible with the usage type. First, we remove all script variables that correspond to the script's usage type variables.
     * Then, returns true if none of the remaining script variables match any usage types variables, and false otherwise.
     *
     * @param scriptVariables Script variables.
     * @param scriptUsageTypeVariables Script usage type variables.
     * @return True if the script variables are valid, false otherwise.
     */
    protected boolean isScriptVariablesValid(Set<String> scriptVariables, List<String> scriptUsageTypeVariables) {
        List<Pair<String, String>> allUsageTypeVariablesAndDescriptions = new ArrayList<>();
        addAllPresetVariables(PresetVariables.class, null, allUsageTypeVariablesAndDescriptions, null);
        List<String> allUsageTypesVariables = allUsageTypeVariablesAndDescriptions.stream().map(Pair::first).collect(Collectors.toList());

        List<String> matchVariables = scriptVariables.stream().filter(scriptUsageTypeVariables::contains).collect(Collectors.toList());
        matchVariables.forEach(scriptVariables::remove);

        return scriptVariables.stream().noneMatch(allUsageTypesVariables::contains);
    }

    /**
     *  Injects variables into JavaScript interpreter. It's necessary to remove all dots from the given variables, as the interpreter
     *  does not interpret the variables as attributes of objects.
     *
     * @param jsInterpreter the {@link JsInterpreter} which the variables will be injected.
     * @param variables the {@link List} with variables to format and inject the formatted variables into interpreter.
     * @return A {@link Map} which has the key as the given variable and the value as the given variable formatted (without dots).
     */
    protected Map<String, String> injectUsageTypeVariables(JsInterpreter jsInterpreter, List<String> variables) {
        Map<String, String> formattedVariables = new HashMap<>();
        for (String variable : variables) {
            String formattedVariable = variable.replace(".", "");
            formattedVariables.put(variable, formattedVariable);
            jsInterpreter.injectVariable(formattedVariable, "false");
        }

        return formattedVariables;
    }

    public QuotaValidateActivationRuleResponse createValidateActivationRuleResponse(String activationRule, String quotaType, Boolean isValid, String message) {
        QuotaValidateActivationRuleResponse response = new QuotaValidateActivationRuleResponse();
        response.setActivationRule(activationRule);
        response.setQuotaType(quotaType);
        response.setValid(isValid);
        response.setMessage(message);
        return response;
    }
}
