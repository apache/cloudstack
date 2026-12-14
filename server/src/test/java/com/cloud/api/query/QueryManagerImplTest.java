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

package com.cloud.api.query;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.cloudstack.acl.SecurityChecker;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ResponseObject;
import org.apache.cloudstack.api.command.admin.host.ListHostTagsCmd;
import org.apache.cloudstack.api.command.admin.storage.ListObjectStoragePoolsCmd;
import org.apache.cloudstack.api.command.admin.user.ListUsersCmd;
import org.apache.cloudstack.api.command.admin.vm.ListAffectedVmsForStorageScopeChangeCmd;
import org.apache.cloudstack.api.command.user.account.ListAccountsCmd;
import org.apache.cloudstack.api.command.user.bucket.ListBucketsCmd;
import org.apache.cloudstack.api.command.user.event.ListEventsCmd;
import org.apache.cloudstack.api.command.user.resource.ListDetailOptionsCmd;
import org.apache.cloudstack.api.response.DetailOptionsResponse;
import org.apache.cloudstack.api.response.EventResponse;
import org.apache.cloudstack.api.response.HostResponse;
import org.apache.cloudstack.api.response.HostTagResponse;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.api.response.ObjectStoreResponse;
import org.apache.cloudstack.api.response.UserResponse;
import org.apache.cloudstack.api.response.VirtualMachineResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.extension.Extension;
import org.apache.cloudstack.extension.ExtensionHelper;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDao;
import org.apache.cloudstack.query.QueryService;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreVO;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.commons.collections.CollectionUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.api.ApiDBUtils;
import com.cloud.api.query.dao.TemplateJoinDao;
import com.cloud.api.query.dao.UserAccountJoinDao;
import com.cloud.api.query.dao.UserVmJoinDao;
import com.cloud.api.query.vo.EventJoinVO;
import com.cloud.api.query.vo.TemplateJoinVO;
import com.cloud.api.query.vo.UserAccountJoinVO;
import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.DedicatedResourceVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DedicatedResourceDao;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.event.EventVO;
import com.cloud.event.dao.EventDao;
import com.cloud.event.dao.EventJoinDao;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.host.HostTagVO;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostTagsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.network.Network;
import com.cloud.network.VNF;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.server.ResourceTag;
import com.cloud.storage.BucketVO;
import com.cloud.storage.ScopeType;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.BucketDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountVO;
import com.cloud.user.DomainManager;
import com.cloud.user.User;
import com.cloud.user.UserVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Pair;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.JoinBuilder;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.vm.NicVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.class)
public class QueryManagerImplTest {
    public static final long USER_ID = 1;
    public static final long ACCOUNT_ID = 1;

    @Spy
    @InjectMocks
    private QueryManagerImpl queryManagerImplSpy;

    @Mock
    EntityManager entityManager;

    @Mock
    AccountManager accountManager;

    @Mock
    EventDao eventDao;

    @Mock
    EventJoinDao eventJoinDao;

    @Mock
    Account accountMock;

    @Mock
    TemplateJoinDao templateJoinDaoMock;

    @Mock
    NicDao nicDao;

    @Mock
    NetworkDao networkDao;

    @Mock
    SearchCriteria searchCriteriaMock;

    @Mock
    ObjectStoreDao objectStoreDao;

    @Mock
    VMInstanceDao vmInstanceDao;

    @Mock
    PrimaryDataStoreDao storagePoolDao;

    @Mock
    HostDao hostDao;

    @Mock
    HostTagsDao hostTagsDao;

    @Mock
    ClusterDao clusterDao;

    @Mock
    BucketDao bucketDao;
    @Mock
    VMTemplateDao templateDao;

    @Mock
    UserVmJoinDao userVmJoinDao;

    @Mock
    UserAccountJoinDao userAccountJoinDao;

    @Mock
    DomainDao domainDao;

    @Mock
    AccountDao accountDao;

    @Mock
    ExtensionHelper extensionHelper;

    @Mock
    DedicatedResourceDao dedicatedResourceDao;

    @Mock
    DomainManager domainManager;

    private AccountVO account;
    private UserVO user;

    @Before
    public void setUp() throws Exception {
        setupCommonMocks();
    }

    @InjectMocks
    private QueryManagerImpl queryManager = new QueryManagerImpl();

    private void setupCommonMocks() {
        account = new AccountVO("testaccount", 1L, "networkdomain", Account.Type.NORMAL, "uuid");
        account.setId(ACCOUNT_ID);
        user = new UserVO(1, "testuser", "password", "firstname", "lastName", "email", "timezone",
                UUID.randomUUID().toString(), User.Source.UNKNOWN);
        CallContext.register(user, account);
        Mockito.when(accountManager.isRootAdmin(account.getId())).thenReturn(false);
        final SearchBuilder<EventVO> eventSearchBuilder = mock(SearchBuilder.class);
        final SearchCriteria<EventVO> eventSearchCriteria = mock(SearchCriteria.class);
        final EventVO eventVO = mock(EventVO.class);
        when(eventSearchBuilder.entity()).thenReturn(eventVO);
        when(eventSearchBuilder.create()).thenReturn(eventSearchCriteria);
        Mockito.when(eventDao.createSearchBuilder()).thenReturn(eventSearchBuilder);
    }

    private ListEventsCmd setupMockListEventsCmd() {
        ListEventsCmd cmd = mock(ListEventsCmd.class);
        Mockito.when(cmd.getEntryTime()).thenReturn(null);
        Mockito.when(cmd.listAll()).thenReturn(true);
        return cmd;
    }

    @Test
    public void searchForEventsSuccess() {
        ListEventsCmd cmd = setupMockListEventsCmd();
        String uuid = UUID.randomUUID().toString();
        Mockito.when(cmd.getResourceId()).thenReturn(uuid);
        Mockito.when(cmd.getResourceType()).thenReturn(ApiCommandResourceType.Network.toString());
        List<EventVO> events = new ArrayList<>();
        events.add(mock(EventVO.class));
        events.add(mock(EventVO.class));
        events.add(mock(EventVO.class));
        Pair<List<EventVO>, Integer> pair = new Pair<>(events, events.size());

        List<EventJoinVO> eventJoins = new ArrayList<>();
        eventJoins.add(mock(EventJoinVO.class));
        eventJoins.add(mock(EventJoinVO.class));
        eventJoins.add(mock(EventJoinVO.class));

        NetworkVO network = mock(NetworkVO.class);
        Mockito.when(network.getId()).thenReturn(1L);
        Mockito.when(network.getAccountId()).thenReturn(account.getId());
        Mockito.when(entityManager.findByUuidIncludingRemoved(Network.class, uuid)).thenReturn(network);
        Mockito.doNothing().when(accountManager).checkAccess(account, SecurityChecker.AccessType.ListEntry, true, network);
        Mockito.when(eventDao.searchAndCount(Mockito.any(), Mockito.any(Filter.class))).thenReturn(pair);
        Mockito.lenient().when(eventJoinDao.searchByIds(Mockito.any())).thenReturn(eventJoins);
        List<EventResponse> respList = new ArrayList<EventResponse>();
        for (EventJoinVO vt : eventJoins) {
            respList.add(eventJoinDao.newEventResponse(vt));
        }
        try (MockedStatic<ViewResponseHelper> ignored = Mockito.mockStatic(ViewResponseHelper.class)) {
            Mockito.when(ViewResponseHelper.createEventResponse(Mockito.any())).thenReturn(respList);
            ListResponse<EventResponse> result = queryManager.searchForEvents(cmd);
            Assert.assertEquals((int) result.getCount(), events.size());
        }
    }

    @Test(expected = InvalidParameterValueException.class)
    public void searchForEventsFailResourceTypeNull() {
        ListEventsCmd cmd  = setupMockListEventsCmd();
        String uuid = UUID.randomUUID().toString();
        Mockito.when(cmd.getResourceId()).thenReturn(uuid);
        Mockito.when(cmd.getResourceType()).thenReturn(null);
        queryManager.searchForEvents(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void searchForEventsFailResourceTypeInvalid() {
        ListEventsCmd cmd  = setupMockListEventsCmd();
        Mockito.when(cmd.getResourceType()).thenReturn("Some");
        queryManager.searchForEvents(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void searchForEventsFailResourceIdInvalid() {
        ListEventsCmd cmd  = setupMockListEventsCmd();
        Mockito.when(cmd.getResourceId()).thenReturn("random");
        Mockito.lenient().when(cmd.getResourceType()).thenReturn(ApiCommandResourceType.VirtualMachine.toString());
        queryManager.searchForEvents(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void searchForEventsFailResourceNotFound() {
        ListEventsCmd cmd  = setupMockListEventsCmd();
        String uuid = UUID.randomUUID().toString();
        Mockito.when(cmd.getResourceId()).thenReturn(uuid);
        Mockito.when(cmd.getResourceType()).thenReturn(ApiCommandResourceType.VirtualMachine.toString());
        Mockito.when(entityManager.findByUuidIncludingRemoved(VirtualMachine.class, uuid)).thenReturn(null);
        queryManager.searchForEvents(cmd);
    }

    @Test(expected = PermissionDeniedException.class)
    public void searchForEventsFailPermissionDenied() {
        ListEventsCmd cmd  = setupMockListEventsCmd();
        String uuid = UUID.randomUUID().toString();
        Mockito.when(cmd.getResourceId()).thenReturn(uuid);
        Mockito.when(cmd.getResourceType()).thenReturn(ApiCommandResourceType.Network.toString());
        NetworkVO network = mock(NetworkVO.class);
        Mockito.when(network.getId()).thenReturn(1L);
        Mockito.when(network.getAccountId()).thenReturn(2L);
        Mockito.when(entityManager.findByUuidIncludingRemoved(Network.class, uuid)).thenReturn(network);
        Mockito.doThrow(new PermissionDeniedException("Denied")).when(accountManager).checkAccess(account, SecurityChecker.AccessType.ListEntry, false, network);
        queryManager.searchForEvents(cmd);
    }

    @Test
    public void listVnfDetailOptionsCmd() {
        ListDetailOptionsCmd cmd = mock(ListDetailOptionsCmd.class);
        when(cmd.getResourceType()).thenReturn(ResourceTag.ResourceObjectType.VnfTemplate);

        DetailOptionsResponse response = queryManager.listDetailOptions(cmd);
        Map<String, List<String>> options = response.getDetails();

        int expectedLength = VNF.AccessDetail.values().length + VNF.VnfDetail.values().length;
        Assert.assertEquals(expectedLength, options.size());
        Set<String> keys = options.keySet();
        for (VNF.AccessDetail detail : VNF.AccessDetail.values()) {
            Assert.assertTrue(keys.contains(detail.name().toLowerCase()));
        }
        for (VNF.VnfDetail detail : VNF.VnfDetail.values()) {
            Assert.assertTrue(keys.contains(detail.name().toLowerCase()));
        }
        List<String> expectedAccessMethods = Arrays.stream(VNF.AccessMethod.values()).map(method -> method.toString()).sorted().collect(Collectors.toList());
        Assert.assertEquals(expectedAccessMethods, options.get(VNF.AccessDetail.ACCESS_METHODS.name().toLowerCase()));

    }

    @Test
    public void applyPublicTemplateRestrictionsTestDoesNotApplyRestrictionsWhenCallerIsRootAdmin() {
        Mockito.when(accountMock.getType()).thenReturn(Account.Type.ADMIN);

        queryManagerImplSpy.applyPublicTemplateSharingRestrictions(searchCriteriaMock, accountMock);

        verify(searchCriteriaMock, Mockito.never()).addAnd(Mockito.anyString(), Mockito.any(), Mockito.any());
    }

    @Test
    public void applyPublicTemplateRestrictionsTestAppliesRestrictionsWhenCallerIsNotRootAdmin() {
        long callerDomainId = 1L;
        long sharableDomainId = 2L;
        long unsharableDomainId = 3L;

        Mockito.when(accountMock.getType()).thenReturn(Account.Type.NORMAL);

        Mockito.when(accountMock.getDomainId()).thenReturn(callerDomainId);
        TemplateJoinVO templateMock1 = mock(TemplateJoinVO.class);
        Mockito.when(templateMock1.getDomainId()).thenReturn(callerDomainId);
        Mockito.lenient().doReturn(QueryService.PublicTemplateSharing.DOMAIN).when(queryManagerImplSpy).getDomainPublicTemplateSharing(callerDomainId);

        TemplateJoinVO templateMock2 = mock(TemplateJoinVO.class);
        Mockito.when(templateMock2.getDomainId()).thenReturn(sharableDomainId);
        Mockito.doReturn(QueryService.PublicTemplateSharing.ALL).when(queryManagerImplSpy).getDomainPublicTemplateSharing(sharableDomainId);

        TemplateJoinVO templateMock3 = mock(TemplateJoinVO.class);
        Mockito.when(templateMock3.getDomainId()).thenReturn(unsharableDomainId);
        Mockito.doReturn(QueryService.PublicTemplateSharing.DOMAIN).when(queryManagerImplSpy).getDomainPublicTemplateSharing(unsharableDomainId);

        List<TemplateJoinVO> publicTemplates = List.of(templateMock1, templateMock2, templateMock3);
        Mockito.when(templateJoinDaoMock.listPublicTemplates()).thenReturn(publicTemplates);

        queryManagerImplSpy.applyPublicTemplateSharingRestrictions(searchCriteriaMock, accountMock);

        verify(searchCriteriaMock).addAnd("domainId", SearchCriteria.Op.NOTIN, unsharableDomainId);
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestDoesNotAddWhenCallerBelongsToDomain() {
        long domainId = 1L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(domainId);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertEquals(0, set.size());
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestAddsWhenDomainDoesNotShareTemplates() {
        long domainId = 1L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(2L);
        Mockito.doReturn(QueryService.PublicTemplateSharing.DOMAIN).when(queryManagerImplSpy).getDomainPublicTemplateSharing(domainId);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertTrue(set.contains(domainId));
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestDoesNotAddWhenDomainSharesWithAll() {
        long domainId = 1L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(2L);
        Mockito.doReturn(QueryService.PublicTemplateSharing.ALL).when(queryManagerImplSpy).getDomainPublicTemplateSharing(domainId);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertTrue(set.isEmpty());
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestDoesNotAddWhenSharedWithSubdomainsAndCallerInSubdomain() {
        long domainId = 1L;
        long subdomainId = 2L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(subdomainId);
        Mockito.doReturn(QueryService.PublicTemplateSharing.SUBDOMAINS).when(queryManagerImplSpy).getDomainPublicTemplateSharing(domainId);
        Mockito.when(domainDao.isChildDomain(domainId, subdomainId)).thenReturn(true);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertTrue(set.isEmpty());
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestAddsWhenSharedWithSubdomainsAndCallerInOtherDomain() {
        long domainId = 1L;
        long otherDomainId = 3L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(otherDomainId);
        Mockito.when(accountMock.getType()).thenReturn(Account.Type.NORMAL);
        Mockito.doReturn(QueryService.PublicTemplateSharing.SUBDOMAINS).when(queryManagerImplSpy).getDomainPublicTemplateSharing(domainId);
        Mockito.when(domainDao.isChildDomain(domainId, otherDomainId)).thenReturn(false);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertTrue(set.contains(domainId));
    }

    @Test
    public void addDomainIdToSetIfDomainDoesNotShareTemplatesTestAddsWhenNotSharedAndCallerInSubdomain() {
        long domainId = 1L;
        long subdomainId = 2L;
        Set<Long> set = new HashSet<>();

        Mockito.when(accountMock.getDomainId()).thenReturn(subdomainId);
        Mockito.doReturn(QueryService.PublicTemplateSharing.DOMAIN).when(queryManagerImplSpy).getDomainPublicTemplateSharing(domainId);

        queryManagerImplSpy.addDomainIdToSetIfDomainDoesNotShareTemplates(domainId, accountMock, set);

        Assert.assertTrue(set.contains(domainId));
        Mockito.verify(domainDao, Mockito.never()).isChildDomain(Mockito.anyLong(), Mockito.anyLong());
    }

    @Test
    public void isWithinDomainHierarchyTestTrueForDomainAdminOfParentDomain() {
        long domainId = 2L;
        long parentDomainId = 1L;

        Mockito.when(accountMock.getDomainId()).thenReturn(parentDomainId);
        Mockito.when(accountMock.getType()).thenReturn(Account.Type.DOMAIN_ADMIN);
        Mockito.when(domainDao.isChildDomain(domainId, parentDomainId)).thenReturn(false);
        Mockito.when(domainDao.isChildDomain(parentDomainId, domainId)).thenReturn(true);

        Assert.assertTrue(queryManagerImplSpy.isWithinDomainHierarchy(domainId, accountMock));
    }

    @Test
    public void isWithinDomainHierarchyTestFalseForNormalUserOfParentDomain() {
        long domainId = 2L;
        long parentDomainId = 1L;

        Mockito.when(accountMock.getDomainId()).thenReturn(parentDomainId);
        Mockito.when(accountMock.getType()).thenReturn(Account.Type.NORMAL);
        Mockito.when(domainDao.isChildDomain(domainId, parentDomainId)).thenReturn(false);

        Assert.assertFalse(queryManagerImplSpy.isWithinDomainHierarchy(domainId, accountMock));
    }

    @Test
    public void publicTemplateSharingFromConfigValueTestLegacyBooleanValues() {
        Assert.assertEquals(QueryService.PublicTemplateSharing.ALL, QueryService.PublicTemplateSharing.fromConfigValue("true"));
        Assert.assertEquals(QueryService.PublicTemplateSharing.ALL, QueryService.PublicTemplateSharing.fromConfigValue("TRUE"));
        Assert.assertEquals(QueryService.PublicTemplateSharing.DOMAIN, QueryService.PublicTemplateSharing.fromConfigValue("false"));
        Assert.assertEquals(QueryService.PublicTemplateSharing.DOMAIN, QueryService.PublicTemplateSharing.fromConfigValue("False"));
    }

    @Test
    public void publicTemplateSharingFromConfigValueTestSubdomains() {
        Assert.assertEquals(QueryService.PublicTemplateSharing.SUBDOMAINS, QueryService.PublicTemplateSharing.fromConfigValue("subdomains"));
        Assert.assertEquals(QueryService.PublicTemplateSharing.SUBDOMAINS, QueryService.PublicTemplateSharing.fromConfigValue(" SubDomains "));
    }

    @Test
    public void publicTemplateSharingFromConfigValueTestUnknownValuesAreTreatedAsFalse() {
        Assert.assertEquals(QueryService.PublicTemplateSharing.DOMAIN, QueryService.PublicTemplateSharing.fromConfigValue(null));
        Assert.assertEquals(QueryService.PublicTemplateSharing.DOMAIN, QueryService.PublicTemplateSharing.fromConfigValue("yes"));
    }

    @Test
    public void publicTemplateSharingFromConfigValueStrictTestUnknownValueIsEmpty() {
        Assert.assertTrue(QueryService.PublicTemplateSharing.fromConfigValueStrict("yes").isEmpty());
        Assert.assertTrue(QueryService.PublicTemplateSharing.fromConfigValueStrict(null).isEmpty());
        Assert.assertTrue(QueryService.PublicTemplateSharing.fromConfigValueStrict("subdomains").isPresent());
    }

    @Test
    public void publicTemplateSharingConfigOptionsTest() {
        Assert.assertEquals("true,subdomains,false", QueryService.PublicTemplateSharing.configOptions());
    }

    @Test
    public void sharePublicTemplatesWithOtherDomainsDefaultValueIsTrue() {
        Assert.assertEquals("true", QueryService.SharePublicTemplatesWithOtherDomains.defaultValue());
    }

    @Test
    public void testSearchForObjectStores() {
        ListObjectStoragePoolsCmd cmd = new ListObjectStoragePoolsCmd();
        List<ObjectStoreVO> objectStores = new ArrayList<>();
        ObjectStoreVO os1 = new ObjectStoreVO();
        os1.setName("MinIOStore");
        ObjectStoreVO os2 = new ObjectStoreVO();
        os1.setName("Simulator");
        objectStores.add(os1);
        objectStores.add(os2);
        SearchBuilder<ObjectStoreVO> sb = mock(SearchBuilder.class);
        ObjectStoreVO objectStoreVO = mock(ObjectStoreVO.class);
        when(sb.entity()).thenReturn(objectStoreVO);
        when(objectStoreDao.createSearchBuilder()).thenReturn(sb);
        when(objectStoreDao.searchAndCount(any(), any())).thenReturn(new Pair<>(objectStores, 2));
        ListResponse<ObjectStoreResponse> result = queryManagerImplSpy.searchForObjectStores(cmd);
        assertEquals(2, result.getCount().intValue());
    }

    @Test
    public void testSearchForBuckets() {
        ListBucketsCmd listBucketsCmd = new ListBucketsCmd();
        List<BucketVO> buckets = new ArrayList<>();
        BucketVO b1 = new BucketVO();
        b1.setName("test-bucket-1");
        BucketVO b2 = new BucketVO();
        b2.setName("test-bucket-1");
        buckets.add(b1);
        buckets.add(b2);
        SearchBuilder<BucketVO> sb = mock(SearchBuilder.class);
        BucketVO bucketVO = mock(BucketVO.class);
        when(sb.entity()).thenReturn(bucketVO);
        when(bucketDao.createSearchBuilder()).thenReturn(sb);
        when(bucketDao.searchAndCount(any(), any())).thenReturn(new Pair<>(buckets, 2));
        queryManagerImplSpy.searchForBuckets(listBucketsCmd);
    }

    @Test
    public void testGetHostTagsFromTemplateForServiceOfferingsListingNoTemplateId() {
        Assert.assertTrue(CollectionUtils.isEmpty(queryManager.getHostTagsFromTemplateForServiceOfferingsListing(mock(AccountVO.class), null)));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetHostTagsFromTemplateForServiceOfferingsListingException() {
        queryManager.getHostTagsFromTemplateForServiceOfferingsListing(mock(AccountVO.class), 1L);
    }

    @Test(expected = PermissionDeniedException.class)
    public void testGetHostTagsForServiceOfferingsListingNoAccess() {
        long templateId = 1L;
        Account account = mock(Account.class);
        Mockito.when(account.getType()).thenReturn(Account.Type.NORMAL);
        VMTemplateVO template = mock(VMTemplateVO.class);
        Mockito.when(templateDao.findByIdIncludingRemoved(templateId)).thenReturn(template);
        Mockito.lenient().doThrow(PermissionDeniedException.class).when(accountManager).checkAccess(account, null, false, template);
        queryManager.getHostTagsFromTemplateForServiceOfferingsListing(account, templateId);
    }

    @Test
    public void testGetHostTagsFromTemplateForServiceOfferingsListingAdmin() {
        long templateId = 1L;
        Account account = mock(Account.class);
        Mockito.when(account.getType()).thenReturn(Account.Type.ADMIN);
        VMTemplateVO template = mock(VMTemplateVO.class);
        Mockito.when(template.getTemplateTag()).thenReturn("tag");
        Mockito.when(templateDao.findByIdIncludingRemoved(templateId)).thenReturn(template);
        Mockito.lenient().doThrow(PermissionDeniedException.class).when(accountManager).checkAccess(account, null, false, template);
        List<String> result = queryManager.getHostTagsFromTemplateForServiceOfferingsListing(account, templateId);
        Assert.assertTrue(CollectionUtils.isNotEmpty(result));
    }

    @Test
    public void testGetHostTagsForServiceOfferingsListingSuccess() {
        long templateId = 1L;
        Account account = mock(Account.class);
        Mockito.when(account.getType()).thenReturn(Account.Type.NORMAL);
        VMTemplateVO template = mock(VMTemplateVO.class);
        Mockito.when(templateDao.findByIdIncludingRemoved(templateId)).thenReturn(template);
        Mockito.lenient().doNothing().when(accountManager).checkAccess(account, null, false, template);
        List<String> result = queryManager.getHostTagsFromTemplateForServiceOfferingsListing(account, templateId);
        Assert.assertTrue(CollectionUtils.isEmpty(result));
        Mockito.when(template.getTemplateTag()).thenReturn("tag");
        result = queryManager.getHostTagsFromTemplateForServiceOfferingsListing(account, templateId);
        Assert.assertTrue(CollectionUtils.isNotEmpty(result));
    }

    @Test
    public void testListAffectedVmsForScopeChange() {
        Long clusterId = 1L;
        Long poolId = 2L;
        Long hostId = 3L;
        Long vmId = 4L;
        String vmName = "VM1";

        ListAffectedVmsForStorageScopeChangeCmd cmd = new ListAffectedVmsForStorageScopeChangeCmd();
        ReflectionTestUtils.setField(cmd, "clusterIdForScopeChange", clusterId);
        ReflectionTestUtils.setField(cmd, "storageId", poolId);

        StoragePoolVO pool = mock(StoragePoolVO.class);
        Mockito.when(pool.getScope()).thenReturn(ScopeType.CLUSTER);
        Mockito.when(storagePoolDao.findById(poolId)).thenReturn(pool);
        ListResponse<VirtualMachineResponse> response = queryManager.listAffectedVmsForStorageScopeChange(cmd);
        Assert.assertEquals(response.getResponses().size(), 0);

        VMInstanceVO instance = mock(VMInstanceVO.class);
        UserVmJoinVO userVM = mock(UserVmJoinVO.class);
        String instanceUuid = String.valueOf(UUID.randomUUID());
        Pair<List<VMInstanceVO>, Integer> vms = new Pair<>(List.of(instance), 1);
        HostVO host = mock(HostVO.class);
        ClusterVO cluster = mock(ClusterVO.class);

        Mockito.when(pool.getScope()).thenReturn(ScopeType.ZONE);
        Mockito.when(instance.getUuid()).thenReturn(instanceUuid);
        Mockito.when(instance.getType()).thenReturn(VirtualMachine.Type.Instance);
        Mockito.when(instance.getHostId()).thenReturn(hostId);
        Mockito.when(instance.getId()).thenReturn(vmId);
        Mockito.when(userVM.getDisplayName()).thenReturn(vmName);
        Mockito.when(vmInstanceDao.listByVmsNotInClusterUsingPool(clusterId, poolId)).thenReturn(vms);
        Mockito.when(userVmJoinDao.findById(vmId)).thenReturn(userVM);
        Mockito.when(hostDao.findById(hostId)).thenReturn(host);
        Mockito.when(host.getClusterId()).thenReturn(clusterId);
        Mockito.when(clusterDao.findById(clusterId)).thenReturn(cluster);

        response = queryManager.listAffectedVmsForStorageScopeChange(cmd);
        Assert.assertEquals(response.getResponses().get(0).getId(), instanceUuid);
        Assert.assertEquals(response.getResponses().get(0).getName(), vmName);
    }

    @Test
    public void testSearchForUsers() {
        ListUsersCmd cmd = mock(ListUsersCmd.class);
        String username = "Admin";
        String accountName = "Admin";
        Account.Type accountType = Account.Type.ADMIN;
        Long domainId = 1L;
        String apiKeyAccess = "Disabled";
        User.Source userSource = User.Source.NATIVE;
        Mockito.when(cmd.getUsername()).thenReturn(username);
        Mockito.when(cmd.getAccountName()).thenReturn(accountName);
        Mockito.when(cmd.getAccountType()).thenReturn(accountType);
        Mockito.when(cmd.getDomainId()).thenReturn(domainId);
        Mockito.when(cmd.getApiKeyAccess()).thenReturn(apiKeyAccess);
        Mockito.when(cmd.getUserSource()).thenReturn(userSource);

        UserAccountJoinVO user = new UserAccountJoinVO();
        DomainVO domain = mock(DomainVO.class);
        SearchBuilder<UserAccountJoinVO> sb = mock(SearchBuilder.class);
        SearchCriteria<UserAccountJoinVO> sc = mock(SearchCriteria.class);
        List<UserAccountJoinVO> users = new ArrayList<>();
        Pair<List<UserAccountJoinVO>, Integer> result = new Pair<>(users, 0);
        UserResponse response = mock(UserResponse.class);

        Mockito.when(userAccountJoinDao.createSearchBuilder()).thenReturn(sb);
        Mockito.when(sb.entity()).thenReturn(user);
        Mockito.when(sb.create()).thenReturn(sc);
        Mockito.when(userAccountJoinDao.searchAndCount(any(SearchCriteria.class), any(Filter.class))).thenReturn(result);

        queryManager.searchForUsers(ResponseObject.ResponseView.Restricted, cmd);

        verify(sc).setParameters("username", username);
        verify(sc).setParameters("accountName", accountName);
        verify(sc).setParameters("type", accountType);
        verify(sc).setParameters("domainId", domainId);
        verify(sc).setParameters("apiKeyAccess", false);
        verify(sc).setParameters("userSource", userSource.toString());
        verify(userAccountJoinDao, Mockito.times(1)).searchAndCount(
                any(SearchCriteria.class), any(Filter.class));
    }

    @Test
    public void getDedicatedHostIdsForDomainReturnsEmptyWhenNoDedications() {
        AccountVO caller = createAccount("domain-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(new ArrayList<>());

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void getDedicatedHostIdsForDomainIncludesHostDedicatedToOwnDomain() {
        AccountVO caller = createAccount("domain-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(
                List.of(new DedicatedResourceVO(null, null, null, 10L, 5L, null, 1L)));

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertEquals(Set.of(10L), new HashSet<>(result));
    }

    @Test
    public void getDedicatedHostIdsForDomainIncludesHostDedicatedToOtherAccountInOwnDomain() {
        // dedications narrowed to a specific account (not the caller's own) within the caller's
        // domain should still be visible to the domain admin
        AccountVO caller = createAccount("domain-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(
                List.of(new DedicatedResourceVO(null, null, null, 99L, 5L, 200L, 1L)));

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertEquals(Set.of(99L), new HashSet<>(result));
    }

    @Test
    public void getDedicatedHostIdsForDomainResolvesClusterPodAndZoneDedicationsToMemberHosts() {
        AccountVO caller = createAccount("domain-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(List.of(
                new DedicatedResourceVO(null, null, 7L, null, 5L, null, 1L),
                new DedicatedResourceVO(null, 8L, null, null, 5L, null, 2L),
                new DedicatedResourceVO(9L, null, null, null, 5L, null, 3L)));
        HostVO host20 = mockHost(20L);
        HostVO host21 = mockHost(21L);
        HostVO host22 = mockHost(22L);
        Mockito.when(hostDao.findByClusterId(7L)).thenReturn(List.of(host20));
        Mockito.when(hostDao.findByPodId(8L)).thenReturn(List.of(host21));
        Mockito.when(hostDao.findByDataCenterId(9L)).thenReturn(List.of(host22));

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertEquals(Set.of(20L, 21L, 22L), new HashSet<>(result));
    }

    @Test
    public void getDedicatedHostIdsForDomainIncludesSubDomainDedications() {
        // domain admin of the parent domain "Acme" should see a host dedicated to its sub-domain "Acme/EU"
        AccountVO caller = createAccount("acme-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L, 6L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(new ArrayList<>());
        Mockito.when(dedicatedResourceDao.listAllByDomainId(6L)).thenReturn(
                List.of(new DedicatedResourceVO(null, null, null, 30L, 6L, null, 1L)));

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertEquals(Set.of(30L), new HashSet<>(result));
    }

    @Test
    public void getDedicatedHostIdsForDomainExcludesParentDomainDedications() {
        // domain admin of the sub-domain "Acme/EU" must NOT see a host dedicated to its parent domain "Acme"
        AccountVO caller = createAccount("eu-admin", 6L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/EU/");
        Mockito.when(domainDao.findById(6L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/EU/")).thenReturn(new HashSet<>(List.of(6L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(6L)).thenReturn(new ArrayList<>());

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertTrue(result.isEmpty());
        Mockito.verify(dedicatedResourceDao, Mockito.never()).listAllByDomainId(5L);
    }

    @Test
    public void getDedicatedHostIdsForDomainDeduplicatesHostIds() {
        AccountVO caller = createAccount("domain-admin", 5L, 100L);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        // host 40 is dedicated directly, and also belongs to a cluster that is separately dedicated
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(List.of(
                new DedicatedResourceVO(null, null, null, 40L, 5L, null, 1L),
                new DedicatedResourceVO(null, null, 7L, null, 5L, null, 2L)));
        HostVO host40 = mockHost(40L);
        HostVO host41 = mockHost(41L);
        Mockito.when(hostDao.findByClusterId(7L)).thenReturn(List.of(host40, host41));

        List<Long> result = invokeGetDedicatedHostIdsForDomain(caller);

        Assert.assertEquals(2, result.size());
        Assert.assertEquals(Set.of(40L, 41L), new HashSet<>(result));
    }

    @Test
    public void searchForHostTagsRootAdminSkipsDedicationFiltering() {
        Mockito.when(accountManager.isRootAdmin(account.getId())).thenReturn(true);
        ListHostTagsCmd cmd = Mockito.mock(ListHostTagsCmd.class);
        setupHostTagSearchBuilder(new Pair<>(new ArrayList<>(), 0));

        try (MockedStatic<ViewResponseHelper> ignored = Mockito.mockStatic(ViewResponseHelper.class)) {
            Mockito.when(ViewResponseHelper.createHostTagResponse(Mockito.any())).thenReturn(new ArrayList<>());
            ListResponse<HostTagResponse> response = queryManager.searchForHostTags(cmd);
            Assert.assertEquals(0, response.getCount().intValue());
        }

        Mockito.verifyNoInteractions(dedicatedResourceDao);
        Mockito.verifyNoInteractions(domainManager);
    }

    @Test
    public void searchForHostTagsNonRootAdminWithNoDedicatedHostsReturnsEmptyWithoutQuerying() {
        account.setDomainId(5L);
        Mockito.when(accountManager.isRootAdmin(account.getId())).thenReturn(false);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(new ArrayList<>());
        ListHostTagsCmd cmd = Mockito.mock(ListHostTagsCmd.class);
        setupHostTagSearchBuilder(null);

        try (MockedStatic<ViewResponseHelper> ignored = Mockito.mockStatic(ViewResponseHelper.class)) {
            Mockito.when(ViewResponseHelper.createHostTagResponse(Mockito.any())).thenReturn(new ArrayList<>());
            ListResponse<HostTagResponse> response = queryManager.searchForHostTags(cmd);
            Assert.assertEquals(0, response.getCount().intValue());
        }

        Mockito.verify(hostTagsDao, Mockito.never()).searchAndCount(Mockito.any(), Mockito.any());
    }

    @Test
    public void searchForHostTagsNonRootAdminRestrictsQueryToDedicatedHostIds() {
        account.setDomainId(5L);
        Mockito.when(accountManager.isRootAdmin(account.getId())).thenReturn(false);
        DomainVO callerDomain = Mockito.mock(DomainVO.class);
        Mockito.when(callerDomain.getPath()).thenReturn("/Acme/");
        Mockito.when(domainDao.findById(5L)).thenReturn(callerDomain);
        Mockito.when(domainManager.getDomainChildrenIds("/Acme/")).thenReturn(new HashSet<>(List.of(5L)));
        Mockito.when(dedicatedResourceDao.listAllByDomainId(5L)).thenReturn(
                List.of(new DedicatedResourceVO(null, null, null, 10L, 5L, null, 1L)));
        ListHostTagsCmd cmd = Mockito.mock(ListHostTagsCmd.class);

        HostTagVO tagVO = Mockito.mock(HostTagVO.class);
        Mockito.when(tagVO.getId()).thenReturn(1L);
        SearchCriteria<HostTagVO> sc = setupHostTagSearchBuilder(new Pair<>(List.of(tagVO), 1));
        Mockito.when(hostTagsDao.searchByIds(Mockito.any())).thenReturn(List.of(tagVO));

        try (MockedStatic<ViewResponseHelper> ignored = Mockito.mockStatic(ViewResponseHelper.class)) {
            Mockito.when(ViewResponseHelper.createHostTagResponse(Mockito.any())).thenReturn(List.of(Mockito.mock(HostTagResponse.class)));
            ListResponse<HostTagResponse> response = queryManager.searchForHostTags(cmd);
            Assert.assertEquals(1, response.getCount().intValue());
        }

        Mockito.verify(sc).setParameters("hostId", new Object[]{10L});
    }

    private AccountVO createAccount(String name, long domainId, long accountId) {
        AccountVO acct = new AccountVO(name, domainId, "networkdomain", Account.Type.DOMAIN_ADMIN, UUID.randomUUID().toString());
        acct.setId(accountId);
        return acct;
    }

    private HostVO mockHost(long hostId) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getId()).thenReturn(hostId);
        return host;
    }

    private List<Long> invokeGetDedicatedHostIdsForDomain(Account caller) {
        return (List<Long>) ReflectionTestUtils.invokeMethod(queryManager, "getDedicatedHostIdsForDomain", caller);
    }

    @SuppressWarnings("unchecked")
    private SearchCriteria<HostTagVO> setupHostTagSearchBuilder(Pair<List<HostTagVO>, Integer> searchResult) {
        SearchBuilder<HostTagVO> sb = Mockito.mock(SearchBuilder.class);
        HostTagVO entity = Mockito.mock(HostTagVO.class);
        SearchCriteria<HostTagVO> sc = Mockito.mock(SearchCriteria.class);
        Mockito.when(sb.entity()).thenReturn(entity);
        Mockito.when(sb.create()).thenReturn(sc);
        Mockito.when(hostTagsDao.createSearchBuilder()).thenReturn(sb);
        if (searchResult != null) {
            Mockito.when(hostTagsDao.searchAndCount(Mockito.eq(sc), Mockito.any(Filter.class))).thenReturn(searchResult);
        }
        return sc;
    }

    @Test
    public void testSearchForAccounts() {
        ListAccountsCmd cmd = mock(ListAccountsCmd.class);
        Long domainId = 1L;
        String accountName = "Admin";
        Account.Type accountType = Account.Type.ADMIN;
        String apiKeyAccess = "Enabled";
        Mockito.when(cmd.getId()).thenReturn(null);
        Mockito.when(cmd.getDomainId()).thenReturn(domainId);
        Mockito.when(cmd.getSearchName()).thenReturn(accountName);
        Mockito.when(cmd.getAccountType()).thenReturn(accountType);
        Mockito.when(cmd.getApiKeyAccess()).thenReturn(apiKeyAccess);

        DomainVO domain = mock(DomainVO.class);
        SearchBuilder<AccountVO> sb = mock(SearchBuilder.class);
        SearchCriteria<AccountVO> sc = mock(SearchCriteria.class);
        Pair<List<AccountVO>, Integer> uniqueAccountPair = new Pair<>(new ArrayList<>(), 0);
        Mockito.when(domainDao.findById(domainId)).thenReturn(domain);
        Mockito.doNothing().when(accountManager).checkAccess(account, domain);

        Mockito.when(accountDao.createSearchBuilder()).thenReturn(sb);
        Mockito.when(sb.entity()).thenReturn(account);
        Mockito.when(sb.create()).thenReturn(sc);
        Mockito.when(accountDao.searchAndCount(any(SearchCriteria.class), any(Filter.class))).thenReturn(uniqueAccountPair);

        try (MockedStatic<ApiDBUtils> apiDBUtilsMocked = Mockito.mockStatic(ApiDBUtils.class)) {
            queryManager.searchForAccounts(cmd);
        }

        verify(sc).setParameters("domainId", domainId);
        verify(sc).setParameters("accountName", accountName);
        verify(sc).setParameters("type", accountType);
        verify(sc).setParameters("apiKeyAccess", true);
        verify(accountDao, Mockito.times(1)).searchAndCount(
                any(SearchCriteria.class), any(Filter.class));
    }

    @Test
    public void updateHostsExtensions_emptyList_noAction() {
        queryManagerImplSpy.updateHostsExtensions(Collections.emptyList());
        // No exception, nothing to verify
    }

    @Test
    public void updateHostsExtensions_nullList_noAction() {
        queryManagerImplSpy.updateHostsExtensions(null);
        // No exception, nothing to verify
    }

    @Test
    public void updateHostsExtensions_withHostResponses_setsExtension() {
        HostResponse host1 = mock(HostResponse.class);
        HostResponse host2 = mock(HostResponse.class);

        when(host1.getClusterInternalId()).thenReturn(1L);
        when(host1.getHypervisor()).thenReturn(Hypervisor.HypervisorType.External.name());
        when(host2.getClusterInternalId()).thenReturn(2L);
        when(host2.getHypervisor()).thenReturn(Hypervisor.HypervisorType.External.name());

        Extension ext1 = mock(Extension.class);
        when(ext1.getUuid()).thenReturn("a");
        Extension ext2 = mock(Extension.class);
        when(ext2.getUuid()).thenReturn("b");

        when(extensionHelper.getExtensionForCluster(1L)).thenReturn(ext1);
        when(extensionHelper.getExtensionForCluster(2L)).thenReturn(ext2);

        List<HostResponse> hosts = Arrays.asList(host1, host2);

        queryManagerImplSpy.updateHostsExtensions(hosts);

        verify(host1).setExtensionId("a");
        verify(host2).setExtensionId("b");
    }

    @Test
    public void testAddVmCurrentClusterHostTags() {
        String tag1 = "tag1";
        String tag2 = "tag2";
        VMInstanceVO vmInstance = mock(VMInstanceVO.class);
        HostVO host = mock(HostVO.class);
        when(vmInstance.getHostId()).thenReturn(null);
        when(vmInstance.getLastHostId()).thenReturn(1L);
        when(hostDao.findById(1L)).thenReturn(host);
        when(host.getClusterId()).thenReturn(1L);
        when(hostTagsDao.listByClusterId(1L)).thenReturn(Arrays.asList(tag1, tag2));

        List<String> hostTags = new ArrayList<>(Collections.singleton(tag1));
        queryManagerImplSpy.addVmCurrentClusterHostTags(vmInstance, hostTags);
        assertEquals(2, hostTags.size());
        assertTrue(hostTags.contains(tag2));
    }

    @Test
    public void testAddVmCurrentClusterHostTagsEmptyHostTagsInCluster() {
        String tag1 = "tag1";
        VMInstanceVO vmInstance = mock(VMInstanceVO.class);
        HostVO host = mock(HostVO.class);
        when(vmInstance.getHostId()).thenReturn(null);
        when(vmInstance.getLastHostId()).thenReturn(1L);
        when(hostDao.findById(1L)).thenReturn(host);
        when(host.getClusterId()).thenReturn(1L);
        when(hostTagsDao.listByClusterId(1L)).thenReturn(null);

        List<String> hostTags = new ArrayList<>(Collections.singleton(tag1));
        queryManagerImplSpy.addVmCurrentClusterHostTags(vmInstance, hostTags);
        assertEquals(1, hostTags.size());
        assertTrue(hostTags.contains(tag1));
    }

    private SearchBuilder<NicVO> mockNicSearchBuilder() {
        SearchBuilder<NicVO> nicSearch = mock(SearchBuilder.class);
        when(nicSearch.entity()).thenReturn(mock(NicVO.class));
        when(nicSearch.and()).thenReturn(nicSearch);
        when(nicDao.createSearchBuilder()).thenReturn(nicSearch);
        return nicSearch;
    }

    @Test
    public void testCreateNicSearchBuilderMatchesAssociatedNicsWhenPresent() {
        SearchBuilder<NicVO> nicSearch = mockNicSearchBuilder();

        queryManagerImplSpy.createNicSearchBuilder(null, true);

        verify(nicSearch).op(Mockito.eq("networkId"), any(), Mockito.eq(SearchCriteria.Op.EQ));
        verify(nicSearch).or(Mockito.eq("associatedNicIdIN"), Mockito.<Object>any(), Mockito.eq(SearchCriteria.Op.IN));
        verify(nicSearch).cp();
    }

    @Test
    public void testCreateNicSearchBuilderPrimaryOnlyWithoutAssociatedNics() {
        SearchBuilder<NicVO> nicSearch = mockNicSearchBuilder();

        queryManagerImplSpy.createNicSearchBuilder(null, false);

        verify(nicSearch).and(Mockito.eq("networkId"), any(), Mockito.eq(SearchCriteria.Op.EQ));
        verify(nicSearch, never()).or(Mockito.eq("associatedNicIdIN"), Mockito.<Object>any(), Mockito.<SearchCriteria.Op>any());
        verify(networkDao, never()).createSearchBuilder();
    }

    @Test
    public void testCreateNicSearchBuilderJoinsVpcWhenVpcIdGiven() {
        SearchBuilder<NicVO> nicSearch = mockNicSearchBuilder();
        SearchBuilder<NetworkVO> networkSearch = mock(SearchBuilder.class);
        when(networkSearch.entity()).thenReturn(mock(NetworkVO.class));
        when(networkDao.createSearchBuilder()).thenReturn(networkSearch);

        queryManagerImplSpy.createNicSearchBuilder(1L, false);

        verify(nicSearch).join(Mockito.eq("vpc"), Mockito.eq(networkSearch), Mockito.<Object>any(), Mockito.<Object>any(), Mockito.<JoinBuilder.JoinType>any());
    }
}
