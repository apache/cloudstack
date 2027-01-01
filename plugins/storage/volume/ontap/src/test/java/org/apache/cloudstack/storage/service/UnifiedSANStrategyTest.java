/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.cloudstack.storage.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.Scope;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.feign.client.SANFeignClient;
import org.apache.cloudstack.storage.feign.model.Igroup;
import org.apache.cloudstack.storage.feign.model.Initiator;
import org.apache.cloudstack.storage.feign.model.Lun;
import org.apache.cloudstack.storage.feign.model.LunMap;
import org.apache.cloudstack.storage.feign.model.OntapStorage;
import org.apache.cloudstack.storage.feign.model.VolumeQosPolicy;
import org.apache.cloudstack.storage.feign.model.response.OntapResponse;
import org.apache.cloudstack.storage.service.model.AccessGroup;
import org.apache.cloudstack.storage.service.model.CloudStackVolume;
import org.apache.cloudstack.storage.service.model.ProtocolType;
import org.apache.cloudstack.storage.utils.OntapStorageConstants;
import org.apache.cloudstack.storage.utils.OntapStorageUtils;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;

import com.cloud.host.HostVO;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.exception.CloudRuntimeException;

import feign.FeignException;

@ExtendWith(MockitoExtension.class)
class UnifiedSANStrategyTest {

    @Mock
    private SANFeignClient sanFeignClient;

    @Mock
    private org.apache.cloudstack.storage.feign.client.NASFeignClient nasFeignClient;

    @Mock
    private OntapStorage ontapStorage;

    @Mock
    private PrimaryDataStoreInfo primaryDataStoreInfo;

    @Mock
    private Scope scope;

    @Mock
    private StoragePoolDetailsDao storagePoolDetailsDao;

    @Mock
    private VolumeDetailsDao volumeDetailsDao;

    private UnifiedSANStrategy unifiedSANStrategy;
    private String authHeader;

    @BeforeEach
    void setUp() {
        lenient().when(ontapStorage.getStorageIP()).thenReturn("192.168.1.100");
        lenient().when(ontapStorage.getUsername()).thenReturn("admin");
        lenient().when(ontapStorage.getPassword()).thenReturn("password");
        lenient().when(ontapStorage.getSvmName()).thenReturn("svm1");

        unifiedSANStrategy = new UnifiedSANStrategy(ontapStorage);

        // Use reflection to inject the mock SANFeignClient (field is in parent StorageStrategy class)
        try {
            java.lang.reflect.Field sanFeignClientField = StorageStrategy.class.getDeclaredField("sanFeignClient");
            sanFeignClientField.setAccessible(true);
            sanFeignClientField.set(unifiedSANStrategy, sanFeignClient);

            java.lang.reflect.Field nasFeignClientField = StorageStrategy.class.getDeclaredField("nasFeignClient");
            nasFeignClientField.setAccessible(true);
            nasFeignClientField.set(unifiedSANStrategy, nasFeignClient);

            // Also inject the storage field from parent class to ensure proper mocking
            java.lang.reflect.Field storageField = StorageStrategy.class.getDeclaredField("storage");
            storageField.setAccessible(true);
            storageField.set(unifiedSANStrategy, ontapStorage);

            // Inject storagePoolDetailsDao
            java.lang.reflect.Field storagePoolDetailsDaoField = UnifiedSANStrategy.class.getDeclaredField("storagePoolDetailsDao");
            storagePoolDetailsDaoField.setAccessible(true);
            storagePoolDetailsDaoField.set(unifiedSANStrategy, storagePoolDetailsDao);

            // Inject volumeDetailsDao, used to resolve the LUN UUID during resize
            java.lang.reflect.Field volumeDetailsDaoField = UnifiedSANStrategy.class.getDeclaredField("volumeDetailsDao");
            volumeDetailsDaoField.setAccessible(true);
            volumeDetailsDaoField.set(unifiedSANStrategy, volumeDetailsDao);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        authHeader = "Basic YWRtaW46cGFzc3dvcmQ="; // Base64 encoded admin:password
    }

    @Test
    void testCreateCloudStackVolume_Success() {
        // Setup
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun createdLun = new Lun();
        createdLun.setName("/vol/vol1/lun1");
        createdLun.setUuid("lun-uuid-123");

        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(createdLun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);

            // Execute
            CloudStackVolume result = unifiedSANStrategy.createCloudStackVolume(request);

            // Verify
            assertNotNull(result);
            assertNotNull(result.getLun());
            assertEquals("lun-uuid-123", result.getLun().getUuid());
            assertEquals("/vol/vol1/lun1", result.getLun().getName());

            verify(sanFeignClient).createLun(eq(authHeader), eq(true), any(Lun.class));
        }
    }

    @Test
    void testCreateTemplateCache_Success() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getId()).thenReturn(1L);
        when(storagePool.getName()).thenReturn("vol1");
        when(storagePool.getHypervisor()).thenReturn(com.cloud.hypervisor.Hypervisor.HypervisorType.KVM);

        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");

        Lun createdLun = new Lun();
        createdLun.setName("/vol/vol1/cs_tmpl_50");
        createdLun.setUuid("template-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(createdLun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);

            CloudStackVolume result = unifiedSANStrategy.createTemplateCache(
                    storagePool, templateInfo, details, 5368709120L);

            assertNotNull(result);
            assertEquals("template-lun-uuid", result.getLun().getUuid());
            assertEquals("/vol/vol1/cs_tmpl_50", result.getLun().getName());

            ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
            verify(sanFeignClient).createLun(eq(authHeader), eq(true), lunCaptor.capture());
            assertEquals("/vol/vol1/cs_tmpl_50", lunCaptor.getValue().getName());
            assertEquals(5368709120L, lunCaptor.getValue().getSpace().getSize());
        }
    }

    @Test
    void testCreateTemplateCache_UnknownSize_ThrowsException() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getId()).thenReturn(1L);
        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createTemplateCache(storagePool, templateInfo, Map.of(), 0L));
        verify(sanFeignClient, never()).createLun(any(), anyBoolean(), any());
    }

    @Test
    void testCreateTemplateCache_CreateFails_BestEffortDeletesLeftoverLun() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getName()).thenReturn("vol1");
        when(storagePool.getHypervisor()).thenReturn(com.cloud.hypervisor.Hypervisor.HypervisorType.KVM);

        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");

        FeignException createEx = mock(FeignException.class);
        when(createEx.status()).thenReturn(500);
        when(createEx.getMessage()).thenReturn("create failed");

        Lun leftover = new Lun();
        leftover.setName("/vol/vol1/cs_tmpl_50");
        leftover.setUuid("leftover-uuid");
        OntapResponse<Lun> leftoverResponse = new OntapResponse<>();
        leftoverResponse.setRecords(List.of(leftover));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(createEx);
            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(leftoverResponse);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createTemplateCache(storagePool, templateInfo, details, 5368709120L));

            verify(sanFeignClient).deleteLun(eq(authHeader), eq("leftover-uuid"), anyMap());
        }
    }

    @Test
    void testCreateTemplateCache_CreateFails_NoLeftoverLun_SkipsDelete() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getName()).thenReturn("vol1");
        when(storagePool.getHypervisor()).thenReturn(com.cloud.hypervisor.Hypervisor.HypervisorType.KVM);

        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");

        FeignException createEx = mock(FeignException.class);
        when(createEx.status()).thenReturn(500);
        when(createEx.getMessage()).thenReturn("create failed");

        OntapResponse<Lun> empty = new OntapResponse<>();
        empty.setRecords(List.of());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(createEx);
            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(empty);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createTemplateCache(storagePool, templateInfo, details, 5368709120L));

            verify(sanFeignClient, never()).deleteLun(any(), any(), anyMap());
        }
    }

    @Test
    void testCreateTemplateCache_CleanupFailureDoesNotMaskCreateError() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getName()).thenReturn("vol1");
        when(storagePool.getHypervisor()).thenReturn(com.cloud.hypervisor.Hypervisor.HypervisorType.KVM);

        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");

        FeignException createEx = mock(FeignException.class);
        when(createEx.status()).thenReturn(500);
        when(createEx.getMessage()).thenReturn("create failed");

        Lun leftover = new Lun();
        leftover.setName("/vol/vol1/cs_tmpl_50");
        leftover.setUuid("leftover-uuid");
        OntapResponse<Lun> leftoverResponse = new OntapResponse<>();
        leftoverResponse.setRecords(List.of(leftover));

        FeignException deleteEx = mock(FeignException.class);
        when(deleteEx.status()).thenReturn(500);
        when(deleteEx.getMessage()).thenReturn("delete failed");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(createEx);
            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(leftoverResponse);
            doThrow(deleteEx).when(sanFeignClient).deleteLun(eq(authHeader), eq("leftover-uuid"), anyMap());

            CloudRuntimeException thrown = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createTemplateCache(storagePool, templateInfo, details, 5368709120L));
            assertTrue(thrown.getMessage().contains("create failed") || thrown.getMessage().contains("Failed to create"));
        }
    }

    @Test
    void testCreateTemplateCache_CreateFails_MissingSvmName_SkipsLookup() {
        org.apache.cloudstack.storage.datastore.db.StoragePoolVO storagePool =
                mock(org.apache.cloudstack.storage.datastore.db.StoragePoolVO.class);
        when(storagePool.getName()).thenReturn("vol1");
        when(storagePool.getHypervisor()).thenReturn(com.cloud.hypervisor.Hypervisor.HypervisorType.KVM);

        org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo templateInfo =
                mock(org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo.class);
        when(templateInfo.getId()).thenReturn(50L);

        FeignException createEx = mock(FeignException.class);
        when(createEx.status()).thenReturn(500);
        when(createEx.getMessage()).thenReturn("create failed");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(createEx);

            CloudRuntimeException thrown = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createTemplateCache(storagePool, templateInfo, new HashMap<>(), 5368709120L));
            assertTrue(thrown.getMessage().contains("create failed") || thrown.getMessage().contains("Failed to create"));
            verify(sanFeignClient, never()).getLunResponse(any(), anyMap());
            verify(sanFeignClient, never()).deleteLun(any(), any(), anyMap());
        }
    }

    @Test
    void testCreateCloudStackVolume_NullRequest_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createCloudStackVolume(null));
    }

    @Test
    void testCreateCloudStackVolume_FeignException_ThrowsCloudRuntimeException() {
        // Setup
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenThrow(feignException);

            // Execute & Verify
            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createCloudStackVolume(request));
        }
    }

    @Test
    void testCreateCloudStackVolume_MinThroughputRejected_PropagatesOntapError() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        FeignException feignException = mock(FeignException.class);
        when(feignException.getMessage()).thenReturn("Bad Request");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenThrow(feignException);

            CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createCloudStackVolume(request));
            assertTrue(ex.getMessage().contains("Failed to create Lun"));
        }
    }

    @Test
    void testDeleteCloudStackVolume_Success() {
        // Setup
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.deleteLun(eq(authHeader), eq("lun-uuid-123"), anyMap())).thenReturn(null);

            // Execute
            unifiedSANStrategy.deleteCloudStackVolume(request);

            // Verify
            verify(sanFeignClient).deleteLun(eq(authHeader), eq("lun-uuid-123"), anyMap());
        }
    }

    @Test
    void testDeleteCloudStackVolume_NotFound_SkipsDeletion() {
        // Setup
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(feignException).when(sanFeignClient).deleteLun(eq(authHeader), eq("lun-uuid-123"), anyMap());

            // Execute - should not throw exception
            assertDoesNotThrow(() -> unifiedSANStrategy.deleteCloudStackVolume(request));
        }
    }

    @Test
    void testGetCloudStackVolume_Success() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");

        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        lun.setUuid("lun-uuid-123");

        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(lun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            CloudStackVolume result = unifiedSANStrategy.getCloudStackVolume(values);

            // Verify
            assertNotNull(result);
            assertNotNull(result.getLun());
            assertEquals("lun-uuid-123", result.getLun().getUuid());
            assertEquals("/vol/vol1/lun1", result.getLun().getName());
        }
    }

    @Test
    void testGetCloudStackVolume_NotFound_ReturnsNull() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");

        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            CloudStackVolume result = unifiedSANStrategy.getCloudStackVolume(values);

            // Verify
            assertNull(result);
        }
    }

    @Test
    void testCreateAccessGroup_Success() {
        // Setup
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        when(host1.getStorageUrl()).thenReturn("iqn.1993-08.org.debian:01:host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        Igroup createdIgroup = new Igroup();
        createdIgroup.setName("igroup1");

        OntapResponse<Igroup> response = new OntapResponse<>();
        response.setRecords(List.of(createdIgroup));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.createIgroup(eq(authHeader), eq(true), any(Igroup.class)))
                    .thenReturn(response);

            // Execute
            AccessGroup result = unifiedSANStrategy.createAccessGroup(accessGroup);

            // Verify
            assertNotNull(result);
            assertNotNull(result.getIgroup());
            assertEquals("igroup1", result.getIgroup().getName());

            ArgumentCaptor<Igroup> igroupCaptor = ArgumentCaptor.forClass(Igroup.class);
            verify(sanFeignClient).createIgroup(eq(authHeader), eq(true), igroupCaptor.capture());

            Igroup capturedIgroup = igroupCaptor.getValue();
            assertEquals("igroup1", capturedIgroup.getName());
            assertNotNull(capturedIgroup.getInitiators());
            assertEquals(1, capturedIgroup.getInitiators().size());
        }
    }

    @Test
    void testCreateAccessGroup_AlreadyExists_ReturnsSuccessfully() {
        // Setup
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        when(host1.getStorageUrl()).thenReturn("iqn.1993-08.org.debian:01:host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(409);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.createIgroup(eq(authHeader), eq(true), any(Igroup.class)))
                    .thenThrow(feignException);
            Igroup existingIgroup = new Igroup();
            existingIgroup.setName("igroup1");
            OntapResponse<Igroup> existing = new OntapResponse<>();
            existing.setRecords(List.of(existingIgroup));
            when(sanFeignClient.getIgroupResponse(eq(authHeader), any()))
                    .thenReturn(existing);

            // Execute
            AccessGroup result = unifiedSANStrategy.createAccessGroup(accessGroup);

            assertNotNull(result);
            assertEquals("igroup1", result.getIgroup().getName());
        }
    }

    @Test
    void testDeleteAccessGroup_Success() {
        // Setup
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        lenient().when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        Igroup igroup = new Igroup();
        igroup.setName("igroup1");
        // Use reflection to set UUID since there's no setter
        try {
            java.lang.reflect.Field uuidField = Igroup.class.getDeclaredField("uuid");
            uuidField.setAccessible(true);
            uuidField.set(igroup, "igroup-uuid-123");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        OntapResponse<Igroup> response = new OntapResponse<>();
        response.setRecords(List.of(igroup));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            unifiedSANStrategy.deleteAccessGroup(accessGroup);

            // Verify
            verify(sanFeignClient).deleteIgroup(eq(authHeader), eq("igroup-uuid-123"));
        }
    }

    @Test
    void testDeleteAccessGroup_NotFound_SkipsDeletion() {
        // Setup
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        lenient().when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            // Execute - should not throw exception
            assertDoesNotThrow(() -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
        }
    }

    @Test
    void testGetAccessGroup_Success() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "igroup1");

        Igroup igroup = new Igroup();
        igroup.setName("igroup1");

        OntapResponse<Igroup> response = new OntapResponse<>();
        response.setRecords(List.of(igroup));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            AccessGroup result = unifiedSANStrategy.getAccessGroup(values);

            // Verify
            assertNotNull(result);
            assertNotNull(result.getIgroup());
            assertEquals("igroup1", result.getIgroup().getName());
        }
    }

    @Test
    void testEnableLogicalAccess_Success() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLunMap(eq(authHeader), eq(false), any(LunMap.class)))
                    .thenReturn(new OntapResponse<>());

            String result = unifiedSANStrategy.enableLogicalAccess(values);

            assertEquals("", result);
            verify(sanFeignClient).createLunMap(eq(authHeader), eq(false), any(LunMap.class));
            verify(sanFeignClient, never()).getLunMapResponse(any(), anyMap());
        }
    }

    @Test
    void testEnableLogicalAccess_AlreadyMapped_ReturnsLunNumber() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            Exception exception = new RuntimeException("LUN already mapped to this group");
            doThrow(exception).when(sanFeignClient).createLunMap(eq(authHeader), eq(false), any(LunMap.class));

            String result = unifiedSANStrategy.enableLogicalAccess(values);

            assertEquals("", result);
            verify(sanFeignClient, never()).getLunMapResponse(any(), anyMap());
        }
    }

    @Test
    void testDisableLogicalAccess_Success() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doNothing().when(sanFeignClient).deleteLunMap(eq(authHeader), eq("lun-uuid-123"), eq("igroup-uuid-123"));

            // Execute
            unifiedSANStrategy.disableLogicalAccess(values);

            // Verify
            verify(sanFeignClient).deleteLunMap(eq(authHeader), eq("lun-uuid-123"), eq("igroup-uuid-123"));
        }
    }

    @Test
    void testDisableLogicalAccess_NotFound_SkipsDeletion() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(feignException).when(sanFeignClient).deleteLunMap(eq(authHeader), eq("lun-uuid-123"), eq("igroup-uuid-123"));

            // Execute - should not throw exception
            assertDoesNotThrow(() -> unifiedSANStrategy.disableLogicalAccess(values));
        }
    }

    @Test
    void testGetLogicalAccess_Success() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        LunMap lunMap = new LunMap();
        lunMap.setLogicalUnitNumber(3);

        OntapResponse<LunMap> response = new OntapResponse<>();
        response.setRecords(List.of(lunMap));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            String result = unifiedSANStrategy.getLogicalAccess(values);

            // Verify
            assertNotNull(result);
            assertEquals("3", result);
        }
    }

    @Test
    void testGetLogicalAccess_NotFound_ReturnsNull() {
        // Setup
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap()))
                    .thenThrow(new RuntimeException("Not found"));

            // Execute
            String result = unifiedSANStrategy.getLogicalAccess(values);

            // Verify
            assertNull(result);
        }
    }

    @Test
    void testEnsureLunMapped_ExistingMapping_ReturnsLunNumber() {
        // Setup
        String svmName = "svm1";
        String lunName = "/vol/vol1/lun1";
        String accessGroupName = "igroup1";

        LunMap lunMap = new LunMap();
        lunMap.setLogicalUnitNumber(2);

        OntapResponse<LunMap> response = new OntapResponse<>();
        response.setRecords(List.of(lunMap));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            String result = unifiedSANStrategy.ensureLunMapped(svmName, lunName, accessGroupName);

            // Verify
            assertEquals("2", result);
            verify(sanFeignClient, never()).createLunMap(any(), anyBoolean(), any());
        }
    }

    @Test
    void testEnsureLunMapped_CreatesNewMapping_ReturnsLunNumber() {
        // Setup
        String svmName = "svm1";
        String lunName = "/vol/vol1/lun1";
        String accessGroupName = "igroup1";

        LunMap lunMap = new LunMap();
        lunMap.setLogicalUnitNumber(4);

        OntapResponse<LunMap> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        OntapResponse<LunMap> response = new OntapResponse<>();
        response.setRecords(List.of(lunMap));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            // First call returns empty (no existing mapping), second call returns the new mapping
            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap()))
                    .thenReturn(emptyResponse)  // First call - no records
                    .thenReturn(response);      // Second call after creation

            when(sanFeignClient.createLunMap(eq(authHeader), eq(false), any(LunMap.class)))
                    .thenReturn(new OntapResponse<>());

            // Execute
            String result = unifiedSANStrategy.ensureLunMapped(svmName, lunName, accessGroupName);

            ArgumentCaptor<LunMap> requestCaptor = ArgumentCaptor.forClass(LunMap.class);
            verify(sanFeignClient).createLunMap(eq(authHeader), eq(false), requestCaptor.capture());
            assertNull(requestCaptor.getValue().getLogicalUnitNumber());
            assertEquals("", result);
        }
    }

    @Test
    void testValidateInitiatorInAccessGroup_InitiatorFound_ReturnsTrue() {
        // Setup
        String hostInitiator = "iqn.1993-08.org.debian:01:host1";
        String svmName = "svm1";
        String accessGroupName = "igroup1";

        Initiator initiator = new Initiator();
        initiator.setName(hostInitiator);

        Igroup igroup = new Igroup();
        igroup.setName(accessGroupName);
        igroup.setInitiators(List.of(initiator));

        // Execute
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(hostInitiator, svmName, igroup);

        // Verify
        assertTrue(result);
    }

    @Test
    void testValidateInitiatorInAccessGroup_InitiatorNotFound_ReturnsFalse() {
        // Setup
        String hostInitiator = "iqn.1993-08.org.debian:01:host1";
        String svmName = "svm1";
        String accessGroupName = "igroup1";

        Initiator differentInitiator = new Initiator();
        differentInitiator.setName("iqn.1993-08.org.debian:01:host2");

        Igroup igroup = new Igroup();
        igroup.setName(accessGroupName);
        igroup.setInitiators(List.of(differentInitiator));

        // Execute
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(hostInitiator, svmName, igroup);

        // Verify
        assertFalse(result);
    }

    @Test
    void testValidateInitiatorInAccessGroup_EmptyInitiator_ReturnsFalse() {
        Igroup igroup = new Igroup();
        String accessGroupName = "igroup1";
        igroup.setName(accessGroupName);
        Initiator differentInitiator = new Initiator();
        differentInitiator.setName("iqn.1993-08.org.debian:01:host2");
        igroup.setInitiators(List.of(differentInitiator));
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup("", "svm1", igroup);
        assertFalse(result);

        result = unifiedSANStrategy.validateInitiatorInAccessGroup(null, "svm1", igroup);
        assertFalse(result);
    }

    @Test
    void testValidateInitiatorInAccessGroup_IgroupNotFound_ReturnsFalse() {
        // Setup
        String hostInitiator = "iqn.1993-08.org.debian:01:host1";

        Igroup emptyIgroup = new Igroup();
        emptyIgroup.setName("igroup1");
        emptyIgroup.setInitiators(null);

        // Execute
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(hostInitiator, "svm1", emptyIgroup);

        // Verify
        assertFalse(result);
    }

    @Test
    void testCloneCloudStackVolume_Success() {
        Lun.Source source = new Lun.Source();
        source.setUuid("source-lun-uuid");
        Lun.Clone clone = new Lun.Clone();
        clone.setSource(source);
        Lun lun = new Lun();
        lun.setName("/vol/vol1/cloned");
        lun.setClone(clone);

        VolumeInfo volumeInfo = mock(VolumeInfo.class);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(volumeInfo);

        Lun clonedLun = new Lun();
        clonedLun.setName("/vol/vol1/cloned");
        clonedLun.setUuid("cloned-lun-uuid");

        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(clonedLun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);
            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(response);

            CloudStackVolume result = unifiedSANStrategy.cloneCloudStackVolume(request);

            assertNotNull(result);
            assertEquals("cloned-lun-uuid", result.getLun().getUuid());
            assertSame(volumeInfo, result.getVolumeInfo());
            verify(sanFeignClient).createLun(eq(authHeader), eq(true), any(Lun.class));
            verify(sanFeignClient).getLunResponse(eq(authHeader), anyMap());
        }
    }

    private CloudStackVolume copyDestLun(int timeoutSeconds) {
        VolumeInfo srcVolumeInfo = mock(VolumeInfo.class);
        VolumeInfo destVolumeInfo = mock(VolumeInfo.class);
        StoragePoolVO destStoragePool = mock(StoragePoolVO.class);
        when(srcVolumeInfo.getId()).thenReturn(11L);
        when(destVolumeInfo.getName()).thenReturn("lun");
        when(destStoragePool.getName()).thenReturn("dest");
        when(volumeDetailsDao.findDetail(11L, OntapStorageConstants.LUN_DOT_UUID))
                .thenReturn(new VolumeDetailVO(11L, OntapStorageConstants.LUN_DOT_UUID, "source-lun-uuid", false));
        return unifiedSANStrategy.copyCloudStackVolume(srcVolumeInfo, destVolumeInfo, destStoragePool,
                Map.of(OntapStorageConstants.SVM_NAME, "svm1"), timeoutSeconds);
    }

    private void markLunCopyComplete(Lun lun) {
        Lun.Progress progress = new Lun.Progress();
        progress.setPercentComplete(100);
        Lun.Source source = new Lun.Source();
        source.setProgress(progress);
        Lun.Copy copy = new Lun.Copy();
        copy.setSource(source);
        lun.setCopy(copy);
    }

    @Test
    void testCopyCloudStackVolume_UsesCopySourceAndWaitsForCompletion() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(copiedLun));
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);
        markLunCopyComplete(copiedLun);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        CloudStackVolume result = copyDestLun(10);

        assertEquals("copied-lun-uuid", result.getLun().getUuid());
        ArgumentCaptor<Lun> requestCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).createLun(eq(authHeader), eq(true), requestCaptor.capture());
        assertNull(requestCaptor.getValue().getClone());
        assertEquals("source-lun-uuid", requestCaptor.getValue().getCopy().getSource().getUuid());
        assertEquals("/vol/dest/lun", requestCaptor.getValue().getName());
        assertEquals("svm1", requestCaptor.getValue().getSvm().getName());
        verify(sanFeignClient).getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any());
    }

    @Test
    void testCopyCloudStackVolume_RetriesWhenSourceLunIsBusy() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(copiedLun));

        FeignException sourceBusyException = mock(FeignException.class);
        when(sourceBusyException.status()).thenReturn(500);
        when(sourceBusyException.contentUTF8()).thenReturn("{\"error\":{\"code\":\"5375060\"}}");
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                .thenThrow(sourceBusyException)
                .thenReturn(response);
        markLunCopyComplete(copiedLun);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        CloudStackVolume result = copyDestLun(3);

        assertEquals("copied-lun-uuid", result.getLun().getUuid());
        verify(sanFeignClient, times(2)).createLun(eq(authHeader), eq(true), any(Lun.class));
    }

    @Test
    void testCopyCloudStackVolume_ResumesExistingCopyAfterSourceBusyRetry() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> existingCopyResponse = new OntapResponse<>();
        existingCopyResponse.setRecords(List.of(copiedLun));

        FeignException sourceBusyException = mock(FeignException.class);
        when(sourceBusyException.status()).thenReturn(500);
        when(sourceBusyException.contentUTF8()).thenReturn("{\"error\":{\"code\":\"5375060\"}}");
        FeignException copyAlreadyExistsException = mock(FeignException.class);
        when(copyAlreadyExistsException.status()).thenReturn(409);
        when(copyAlreadyExistsException.contentUTF8()).thenReturn("{\"error\":{\"code\":\"7018919\"}}");
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                .thenThrow(sourceBusyException)
                .thenThrow(copyAlreadyExistsException);
        when(sanFeignClient.getLunResponse(authHeader, Map.of(
                OntapStorageConstants.SVM_DOT_NAME, "svm1",
                OntapStorageConstants.NAME, "/vol/dest/lun"))).thenReturn(existingCopyResponse);
        markLunCopyComplete(copiedLun);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        CloudStackVolume result = copyDestLun(3);

        assertEquals("copied-lun-uuid", result.getLun().getUuid());
        verify(sanFeignClient, times(2)).createLun(eq(authHeader), eq(true), any(Lun.class));
        verify(sanFeignClient).getLunResponse(authHeader, Map.of(
                OntapStorageConstants.SVM_DOT_NAME, "svm1",
                OntapStorageConstants.NAME, "/vol/dest/lun"));
        verify(sanFeignClient).getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any());
    }

    @Test
    void testCopyCloudStackVolume_RetriesCreateWhenExistingCopyDestinationIsAbsent() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> createdCopyResponse = new OntapResponse<>();
        createdCopyResponse.setRecords(List.of(copiedLun));
        OntapResponse<Lun> absentDestinationResponse = new OntapResponse<>();

        FeignException sourceBusyException = mock(FeignException.class);
        when(sourceBusyException.status()).thenReturn(500);
        when(sourceBusyException.contentUTF8()).thenReturn("{\"error\":{\"code\":\"5375060\"}}");
        FeignException copyAlreadyExistsException = mock(FeignException.class);
        when(copyAlreadyExistsException.status()).thenReturn(409);
        when(copyAlreadyExistsException.contentUTF8()).thenReturn("{\"error\":{\"code\":\"7018919\"}}");
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                .thenThrow(sourceBusyException)
                .thenThrow(copyAlreadyExistsException)
                .thenReturn(createdCopyResponse);
        when(sanFeignClient.getLunResponse(authHeader, Map.of(
                OntapStorageConstants.SVM_DOT_NAME, "svm1",
                OntapStorageConstants.NAME, "/vol/dest/lun"))).thenReturn(absentDestinationResponse);
        markLunCopyComplete(copiedLun);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        CloudStackVolume result = copyDestLun(3);

        assertEquals("copied-lun-uuid", result.getLun().getUuid());
        verify(sanFeignClient, times(3)).createLun(eq(authHeader), eq(true), any(Lun.class));
        verify(sanFeignClient).getLunResponse(authHeader, Map.of(
                OntapStorageConstants.SVM_DOT_NAME, "svm1",
                OntapStorageConstants.NAME, "/vol/dest/lun"));
        verify(sanFeignClient).getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any());
    }

    @Test
    void testCopyCloudStackVolume_DoesNotResumeUnrelatedExistingCopy() {
        FeignException copyAlreadyExistsException = mock(FeignException.class);
        when(copyAlreadyExistsException.status()).thenReturn(409);
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(copyAlreadyExistsException);

        assertThrows(CloudRuntimeException.class, () -> copyDestLun(3));

        verify(sanFeignClient, never()).getLunResponse(eq(authHeader), anyMap());
    }

    @Test
    void testCopyCloudStackVolume_TimeoutDeletesPartialLun() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(copiedLun));

        Lun.Progress progress = new Lun.Progress();
        progress.setPercentComplete(50);
        progress.setState("copying");
        Lun.Source activeSource = new Lun.Source();
        activeSource.setProgress(progress);
        Lun.Copy activeCopy = new Lun.Copy();
        activeCopy.setSource(activeSource);
        Lun activeLun = new Lun();
        activeLun.setCopy(activeCopy);

        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(activeLun);

        assertThrows(CloudRuntimeException.class, () -> copyDestLun(0));

        verify(sanFeignClient).deleteLun(eq(authHeader), eq("copied-lun-uuid"), anyMap());
    }

    @Test
    void testCopyCloudStackVolume_NullProgressTimesOut() {
        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/dest/lun");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(copiedLun));

        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        assertThrows(CloudRuntimeException.class, () -> copyDestLun(0));

        verify(sanFeignClient).deleteLun(eq(authHeader), eq("copied-lun-uuid"), anyMap());
    }

    private Lun lunWithCopyProgress(Integer percent, String state) {
        Lun.Progress progress = new Lun.Progress();
        progress.setPercentComplete(percent);
        progress.setState(state);
        Lun.Source source = new Lun.Source();
        source.setProgress(progress);
        Lun.Copy copy = new Lun.Copy();
        copy.setSource(source);
        Lun lun = new Lun();
        lun.setCopy(copy);
        return lun;
    }

    private long farDeadline() {
        return System.currentTimeMillis() + 60_000L;
    }

    private FeignException feignExceptionWithStatus(int status) {
        FeignException exception = mock(FeignException.class);
        when(exception.status()).thenReturn(status);
        return exception;
    }

    @Test
    void testWaitForLunCopy_NullLunThrows() {
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any())).thenReturn(null);

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        assertTrue(ex.getMessage().contains("Unable to retrieve ONTAP LUN copy status for Lun [lun-uuid]"));
    }

    @Test
    void testWaitForLunCopy_NotFoundWithinGraceTimeIsRetried() {
        FeignException notFound = feignExceptionWithStatus(404);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any()))
                .thenThrow(notFound)
                .thenReturn(lunWithCopyProgress(100, "complete"));

        assertDoesNotThrow(() -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        verify(sanFeignClient, times(2)).getLunByUUID(eq(authHeader), eq("lun-uuid"), any());
    }

    @Test
    void testWaitForLunCopy_NotFoundAfterGraceTimeThrowsWithCause() {
        FeignException notFound = feignExceptionWithStatus(404);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any())).thenThrow(notFound);
        unifiedSANStrategy.lunCopyStatusGraceMs = 0L;

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        assertSame(notFound, ex.getCause());
    }

    @Test
    void testWaitForLunCopy_NonNotFoundFeignErrorIsNotRetried() {
        FeignException serverError = feignExceptionWithStatus(500);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any())).thenThrow(serverError);

        assertSame(serverError, assertThrows(FeignException.class,
                () -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline())));

        verify(sanFeignClient, times(1)).getLunByUUID(eq(authHeader), eq("lun-uuid"), any());
    }

    @Test
    void testWaitForLunCopy_MissingCopyWithinGraceTimeIsRetried() {
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any()))
                .thenReturn(new Lun())
                .thenReturn(lunWithCopyProgress(100, "complete"));

        assertDoesNotThrow(() -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        verify(sanFeignClient, times(2)).getLunByUUID(eq(authHeader), eq("lun-uuid"), any());
    }

    @Test
    void testWaitForLunCopy_MissingCopyAfterGraceTimeThrows() {
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any())).thenReturn(new Lun());
        unifiedSANStrategy.lunCopyStatusGraceMs = 0L;

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        assertTrue(ex.getMessage().contains("did not return copy details for Lun [lun-uuid]"));
    }

    @Test
    void testWaitForLunCopy_FailedStateThrows() {
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("lun-uuid"), any()))
                .thenReturn(lunWithCopyProgress(40, "failed"));

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.waitForLunCopy(authHeader, "lun-uuid", farDeadline()));

        assertTrue(ex.getMessage().contains("ONTAP LUN copy failed for Lun [lun-uuid]"));
    }

    @Test
    void testCopyCloudStackVolume_BuildsLunCopyRequestFromVolumes() {
        VolumeInfo srcVolumeInfo = mock(VolumeInfo.class);
        VolumeInfo destVolumeInfo = mock(VolumeInfo.class);
        StoragePoolVO destStoragePool = mock(StoragePoolVO.class);
        when(srcVolumeInfo.getId()).thenReturn(11L);
        when(destVolumeInfo.getName()).thenReturn("ROOT-12");
        when(destStoragePool.getName()).thenReturn("destPool");
        when(volumeDetailsDao.findDetail(11L, OntapStorageConstants.LUN_DOT_UUID))
                .thenReturn(new VolumeDetailVO(11L, OntapStorageConstants.LUN_DOT_UUID, "source-lun-uuid", false));
        when(volumeDetailsDao.findDetail(11L, OntapStorageConstants.LUN_DOT_NAME))
                .thenReturn(new VolumeDetailVO(11L, OntapStorageConstants.LUN_DOT_NAME, "/vol/srcPool/ROOT_11", false));

        Lun copiedLun = new Lun();
        copiedLun.setName("/vol/destPool/ROOT_12");
        copiedLun.setUuid("copied-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(copiedLun));
        when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);
        markLunCopyComplete(copiedLun);
        when(sanFeignClient.getLunByUUID(eq(authHeader), eq("copied-lun-uuid"), any())).thenReturn(copiedLun);

        CloudStackVolume result = unifiedSANStrategy.copyCloudStackVolume(srcVolumeInfo, destVolumeInfo, destStoragePool,
                Map.of(OntapStorageConstants.SVM_NAME, "svm1"), 10);

        assertEquals("copied-lun-uuid", result.getLun().getUuid());
        ArgumentCaptor<Lun> requestCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).createLun(eq(authHeader), eq(true), requestCaptor.capture());
        Lun request = requestCaptor.getValue();
        assertEquals("/vol/destPool/ROOT_12", request.getName());
        assertEquals("svm1", request.getSvm().getName());
        assertEquals("source-lun-uuid", request.getCopy().getSource().getUuid());
        assertEquals("/vol/srcPool/ROOT_11", request.getCopy().getSource().getName());
        assertNull(request.getClone());
    }

    @Test
    void testCopyCloudStackVolume_MissingSourceLunUuid_ThrowsException() {
        VolumeInfo srcVolumeInfo = mock(VolumeInfo.class);
        when(srcVolumeInfo.getId()).thenReturn(11L);
        when(volumeDetailsDao.findDetail(11L, OntapStorageConstants.LUN_DOT_UUID)).thenReturn(null);

        assertThrows(CloudRuntimeException.class, () -> unifiedSANStrategy.copyCloudStackVolume(srcVolumeInfo,
                mock(VolumeInfo.class), mock(StoragePoolVO.class), Map.of(OntapStorageConstants.SVM_NAME, "svm1"), 10));
        verify(sanFeignClient, never()).createLun(any(), anyBoolean(), any(Lun.class));
    }

    @Test
    void testCloneCloudStackVolume_NullRequest_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.cloneCloudStackVolume(null));
    }

    @Test
    void testCloneCloudStackVolume_MissingSource_ThrowsException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/cloned");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.cloneCloudStackVolume(request));
    }

    @Test
    void testCloneCloudStackVolume_SnapshotSource_SendsSnapshotQualifiedName() {
        Lun.Source source = new Lun.Source();
        source.setName("/vol/vol1/.snapshot/snap_cs200/source_lun");
        Lun.Clone clone = new Lun.Clone();
        clone.setSource(source);
        Lun lun = new Lun();
        lun.setName("/vol/vol1/new_lun");
        lun.setClone(clone);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun createdLun = new Lun();
        createdLun.setName("/vol/vol1/new_lun");
        createdLun.setUuid("new-lun-uuid");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(createdLun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);
            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(response);

            CloudStackVolume result = unifiedSANStrategy.cloneCloudStackVolume(request);

            assertEquals("new-lun-uuid", result.getLun().getUuid());
            ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
            verify(sanFeignClient).createLun(eq(authHeader), eq(true), lunCaptor.capture());
            assertEquals("/vol/vol1/.snapshot/snap_cs200/source_lun",
                    lunCaptor.getValue().getClone().getSource().getName());
            assertNull(lunCaptor.getValue().getClone().getSource().getUuid());
        }
    }

    @Test
    void testResizeCloudStackVolume_ValidRequest_PatchesSize() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L);

        ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).updateLun(any(), eq("lun-uuid-123"), lunCaptor.capture());
        assertEquals(21474836480L, lunCaptor.getValue().getSpace().getSize());
        assertNull(lunCaptor.getValue().getQosPolicy());
    }

    @Test
    void testResizeCloudStackVolume_PatchesSizeAndQosTogether() {
        VolumeQosPolicy qosPolicy = new VolumeQosPolicy();
        qosPolicy.setName("cs_0_to_5000_iops_svm1");
        qosPolicy.setUuid("qos-uuid");
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        lun.setQosPolicy(qosPolicy);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L);

        ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).updateLun(any(), eq("lun-uuid-123"), lunCaptor.capture());
        assertEquals(21474836480L, lunCaptor.getValue().getSpace().getSize());
        assertEquals("cs_0_to_5000_iops_svm1", lunCaptor.getValue().getQosPolicy().getName());
        assertEquals("qos-uuid", lunCaptor.getValue().getQosPolicy().getUuid());
    }

    @Test
    void testResizeCloudStackVolume_NoUuid_Throws() {
        VolumeInfo volumeInfo = mock(VolumeInfo.class);
        when(volumeInfo.getId()).thenReturn(100L);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(new Lun());
        request.setVolumeInfo(volumeInfo);

        // LUN UUID is absent on the request and cannot be resolved from volume details
        when(volumeDetailsDao.findDetail(100L, OntapStorageConstants.LUN_DOT_UUID)).thenReturn(null);

        assertThrows(CloudRuntimeException.class, () -> unifiedSANStrategy.resizeCloudStackVolume(request, 100L));
        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    @Test
    void testResizeCloudStackVolume_BlankUuidDetail_Throws() {
        VolumeInfo volumeInfo = mock(VolumeInfo.class);
        when(volumeInfo.getId()).thenReturn(100L);
        CloudStackVolume request = new CloudStackVolume();
        request.setVolumeInfo(volumeInfo);
        when(volumeDetailsDao.findDetail(100L, OntapStorageConstants.LUN_DOT_UUID))
                .thenReturn(new VolumeDetailVO(100L, OntapStorageConstants.LUN_DOT_UUID, "   ", false));

        CloudRuntimeException exception = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.resizeCloudStackVolume(request, 100L));

        assertTrue(exception.getMessage().contains("LUN UUID not found"));
        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    @Test
    void testResizeCloudStackVolume_NoVolumeInfo_Throws() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        assertThrows(CloudRuntimeException.class, () -> unifiedSANStrategy.resizeCloudStackVolume(request, 100L));
        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    @Test
    void testResizeCloudStackVolume_UuidResolvedFromVolumeDetails() {
        VolumeInfo volumeInfo = mock(VolumeInfo.class);
        when(volumeInfo.getId()).thenReturn(100L);
        CloudStackVolume request = new CloudStackVolume();
        request.setVolumeInfo(volumeInfo);

        when(volumeDetailsDao.findDetail(100L, OntapStorageConstants.LUN_DOT_UUID))
                .thenReturn(new VolumeDetailVO(100L, OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123", false));

        unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L);

        ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).updateLun(any(), eq("lun-uuid-123"), lunCaptor.capture());
        assertEquals(21474836480L, lunCaptor.getValue().getSpace().getSize());
    }

    @Test
    void testResizeCloudStackVolume_InvalidSize_Throws() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        assertThrows(CloudRuntimeException.class, () -> unifiedSANStrategy.resizeCloudStackVolume(request, 0L));
        assertThrows(CloudRuntimeException.class, () -> unifiedSANStrategy.resizeCloudStackVolume(null, 100L));
        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    @Test
    void testResizeCloudStackVolume_FeignExceptions_Throw() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            for (int status : new int[] {401, 403, 409, 500, -1}) {
                FeignException feignException = mock(FeignException.class);
                when(feignException.status()).thenReturn(status);
                when(feignException.getMessage()).thenReturn(
                        status == -1 ? "connection timed out" : "resize failed");
                doThrow(feignException).when(sanFeignClient)
                        .updateLun(eq(authHeader), eq("lun-uuid-123"), any(Lun.class));

                assertThrows(CloudRuntimeException.class,
                        () -> unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L));
            }
        }
    }

    @Test
    void testResizeCloudStackVolume_DeletedLun_ThrowsSpecificMessage() {
        Lun lun = new Lun();
        lun.setUuid("deleted-lun-uuid");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));
        FeignException notFound = mock(FeignException.class);
        when(notFound.status()).thenReturn(404);
        when(notFound.getMessage()).thenReturn("LUN not found");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.isOntapObjectNotFoundError(notFound))
                    .thenReturn(true);
            doThrow(notFound).when(sanFeignClient)
                    .updateLun(eq(authHeader), eq("deleted-lun-uuid"), any(Lun.class));

            CloudRuntimeException exception = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L));

            assertTrue(exception.getMessage().contains("no longer exists on ONTAP"));
            assertTrue(exception.getMessage().contains("deleted-lun-uuid"));
        }
    }

    @Test
    void testResizeCloudStackVolume_UnexpectedException_IsWrapped() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            doThrow(new IllegalStateException("unexpected failure")).when(sanFeignClient)
                    .updateLun(eq(authHeader), eq("lun-uuid-123"), any(Lun.class));

            CloudRuntimeException exception = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.resizeCloudStackVolume(request, 21474836480L));

            assertTrue(exception.getMessage().contains("Unexpected error"));
            assertTrue(exception.getMessage().contains("unexpected failure"));
        }
    }

    @Test
    void testResizeCloudStackVolume_SameSizePatchIsIdempotent() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        request.setVolumeInfo(mock(VolumeInfo.class));

        unifiedSANStrategy.resizeCloudStackVolume(request, 10737418240L);

        ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
        verify(sanFeignClient).updateLun(any(), eq("lun-uuid-123"), lunCaptor.capture());
        assertEquals(10737418240L, lunCaptor.getValue().getSpace().getSize());
    }

    @Test
    void testCloneCloudStackVolume_EmptyRecords_ThrowsException() {
        Lun.Source source = new Lun.Source();
        source.setUuid("source-lun-uuid");
        Lun.Clone clone = new Lun.Clone();
        clone.setSource(source);
        Lun lun = new Lun();
        lun.setName("/vol/vol1/cloned");
        lun.setClone(clone);

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenReturn(response);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.cloneCloudStackVolume(request));
        }
    }

    @Test
    void testCloneCloudStackVolume_FeignException_ThrowsException() {
        Lun.Source source = new Lun.Source();
        source.setUuid("source-lun-uuid");
        Lun.Clone clone = new Lun.Clone();
        clone.setSource(source);
        Lun lun = new Lun();
        lun.setName("/vol/vol1/cloned");
        lun.setClone(clone);

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("clone failed");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class))).thenThrow(feignException);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.cloneCloudStackVolume(request));
            verify(sanFeignClient, never()).deleteLun(any(), any(), anyMap());
        }
    }

    @Test
    void testSetOntapStorage() {
        OntapStorage newStorage = mock(OntapStorage.class);
        assertDoesNotThrow(() -> unifiedSANStrategy.setOntapStorage(newStorage));
    }

    @Test
    void testUpdateCloudStackVolume_AppliesQosPolicy() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        VolumeQosPolicy qosPolicy = new VolumeQosPolicy();
        qosPolicy.setName("cs_0_to_5000_iops_svm1");
        qosPolicy.setUuid("qos-uuid");
        lun.setQosPolicy(qosPolicy);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.updateLun(eq(authHeader), eq("lun-uuid-123"), any(Lun.class)))
                    .thenReturn(null);

            CloudStackVolume result = unifiedSANStrategy.updateCloudStackVolume(request);

            assertSame(request, result);
            ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
            verify(sanFeignClient).updateLun(eq(authHeader), eq("lun-uuid-123"), lunCaptor.capture());
            assertEquals("cs_0_to_5000_iops_svm1", lunCaptor.getValue().getQosPolicy().getName());
            assertEquals("qos-uuid", lunCaptor.getValue().getQosPolicy().getUuid());
        }
    }

    @Test
    void testUpdateCloudStackVolume_UnexpectedException_IsWrapped() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        VolumeQosPolicy qosPolicy = new VolumeQosPolicy();
        qosPolicy.setName("cs_0_to_500_iops_svm1");
        qosPolicy.setUuid("qos-uuid");
        lun.setQosPolicy(qosPolicy);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.updateLun(eq(authHeader), eq("lun-uuid-123"), any(Lun.class)))
                    .thenThrow(new IllegalStateException("decoder failed"));

            CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.updateCloudStackVolume(request));
            assertTrue(ex.getMessage().contains("Failed to update LUN"));
            assertTrue(ex.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    void testUpdateCloudStackVolume_NoQosPolicy_SkipsPatch() {
        Lun lun = new Lun();
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        CloudStackVolume result = unifiedSANStrategy.updateCloudStackVolume(request);

        assertSame(request, result);
        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    @Test
    void testUpdateCloudStackVolume_InvalidRequest_ThrowsException() {
        CloudStackVolume lunWithoutUuid = new CloudStackVolume();
        lunWithoutUuid.setLun(new Lun());

        assertInvalidIscsiVolumeUpdate(null);
        assertInvalidIscsiVolumeUpdate(new CloudStackVolume());
        assertInvalidIscsiVolumeUpdate(lunWithoutUuid);

        verify(sanFeignClient, never()).updateLun(any(), any(), any());
    }

    private void assertInvalidIscsiVolumeUpdate(CloudStackVolume request) {
        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.updateCloudStackVolume(request));
        assertEquals("Invalid iSCSI volume request", ex.getMessage());
    }

    @Test
    void testUpdateAccessGroup_ReturnsNull() {
        AccessGroup accessGroup = new AccessGroup();
        AccessGroup result = unifiedSANStrategy.updateAccessGroup(accessGroup);
        assertNull(result);
    }

    @Test
    void testCreateAccessGroup_NullPrimaryDataStoreInfo_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_NullDetails_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(null);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_EmptyDetails_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(new HashMap<>());

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_NullHostsToConnect_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        accessGroup.setHostsToConnect(null);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_EmptyHostsToConnect_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        accessGroup.setHostsToConnect(new ArrayList<>());

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_HostWithoutIQN_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        lenient().when(scope.getScopeType()).thenReturn(com.cloud.storage.ScopeType.CLUSTER);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getStorageUrl()).thenReturn("invalid-storage-url");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_HostWithNullStorageUrl_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        lenient().when(scope.getScopeType()).thenReturn(com.cloud.storage.ScopeType.CLUSTER);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getStorageUrl()).thenReturn(null);
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createAccessGroup(accessGroup));
    }

    @Test
    void testCreateAccessGroup_FeignExceptionNon409_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getStorageUrl()).thenReturn("iqn.1993-08.org.debian:01:host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.createIgroup(eq(authHeader), eq(true), any(Igroup.class)))
                    .thenThrow(feignException);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createAccessGroup(accessGroup));
        }
    }

    @Test
    void testCreateAccessGroup_EmptyResponseRecords_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        accessGroup.setScope(scope);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getStorageUrl()).thenReturn("iqn.1993-08.org.debian:01:host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        OntapResponse<Igroup> response = new OntapResponse<>();
        response.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.createIgroup(eq(authHeader), eq(true), any(Igroup.class)))
                    .thenReturn(response);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createAccessGroup(accessGroup));
        }
    }

    @Test
    void testDeleteAccessGroup_NullAccessGroup_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.deleteAccessGroup(null));
    }

    @Test
    void testDeleteAccessGroup_NullPrimaryDataStoreInfo_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
    }

    @Test
    void testDeleteAccessGroup_EmptyIgroupUuid_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        Igroup igroup = new Igroup();
        igroup.setName("igroup1");
        // UUID is null

        OntapResponse<Igroup> response = new OntapResponse<>();
        response.setRecords(List.of(igroup));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenReturn(response);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
        }
    }

    @Test
    void testDeleteAccessGroup_FeignExceptionNon404_ThrowsException() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);

        Map<String, String> details = new HashMap<>();
        details.put(OntapStorageConstants.SVM_NAME, "svm1");
        details.put(OntapStorageConstants.PROTOCOL, ProtocolType.ISCSI.name());

        lenient().when(storagePoolDetailsDao.listDetailsKeyPairs(1L)).thenReturn(details);

        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
        }
    }

    @Test
    void testGetAccessGroup_NullValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getAccessGroup(null));
    }

    @Test
    void testGetAccessGroup_EmptyValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getAccessGroup(new HashMap<>()));
    }

    @Test
    void testGetAccessGroup_NullSvmName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.NAME, "igroup1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getAccessGroup(values));
    }

    @Test
    void testGetAccessGroup_NullIgroupName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getAccessGroup(values));
    }

    @Test
    void testGetAccessGroup_FeignExceptionNon404_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "igroup1");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.getAccessGroup(values));
        }
    }

    @Test
    void testGetCloudStackVolume_NullValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getCloudStackVolume(null));
    }

    @Test
    void testGetCloudStackVolume_EmptyValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getCloudStackVolume(new HashMap<>()));
    }

    @Test
    void testGetCloudStackVolume_NullSvmName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getCloudStackVolume(values));
    }

    @Test
    void testGetCloudStackVolume_NullLunName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getCloudStackVolume(values));
    }

    @Test
    void testGetCloudStackVolume_FeignExceptionNon404_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.getCloudStackVolume(values));
        }
    }

    @Test
    void testEnableLogicalAccess_NullValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(null));
    }

    @Test
    void testEnableLogicalAccess_MissingSvmName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testEnableLogicalAccess_MissingLunName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testEnableLogicalAccess_MissingIgroupName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testEnableLogicalAccess_FetchLunMapFails_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(new RuntimeException("ONTAP unavailable")).when(sanFeignClient)
                    .createLunMap(eq(authHeader), eq(false), any(LunMap.class));

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.enableLogicalAccess(values));
        }
    }

    @Test
    void testDisableLogicalAccess_NullValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.disableLogicalAccess(null));
    }

    @Test
    void testDisableLogicalAccess_MissingLunUuid_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.disableLogicalAccess(values));
    }

    @Test
    void testDisableLogicalAccess_MissingIgroupUuid_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.disableLogicalAccess(values));
    }

    @Test
    void testDisableLogicalAccess_FeignExceptionNon404_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(feignException).when(sanFeignClient).deleteLunMap(eq(authHeader), eq("lun-uuid-123"), eq("igroup-uuid-123"));

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.disableLogicalAccess(values));
        }
    }

    @Test
    void testGetLogicalAccess_NullValues_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getLogicalAccess(null));
    }

    @Test
    void testGetLogicalAccess_MissingSvmName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getLogicalAccess(values));
    }

    @Test
    void testEnsureLunMapped_CreateNewMapping_Success() {
        String svmName = "svm1";
        String lunName = "/vol/vol1/lun1";
        String accessGroupName = "igroup1";

        OntapResponse<LunMap> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap()))
                    .thenReturn(emptyResponse);

            when(sanFeignClient.createLunMap(eq(authHeader), eq(false), any(LunMap.class)))
                    .thenReturn(new OntapResponse<>());

            String result = unifiedSANStrategy.ensureLunMapped(svmName, lunName, accessGroupName);

            assertEquals("", result);
            verify(sanFeignClient).createLunMap(eq(authHeader), eq(false), any(LunMap.class));
        }
    }

    @Test
    void testEnsureLunMapped_FailedToMap_ThrowsException() {
        String svmName = "svm1";
        String lunName = "/vol/vol1/lun1";
        String accessGroupName = "igroup1";

        OntapResponse<LunMap> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap()))
                    .thenReturn(emptyResponse);

            doThrow(new RuntimeException("ONTAP unavailable")).when(sanFeignClient)
                    .createLunMap(eq(authHeader), eq(false), any(LunMap.class));

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.ensureLunMapped(svmName, lunName, accessGroupName));
        }
    }

    @Test
    void testValidateInitiatorInAccessGroup_NullIgroupInitiators_ReturnsFalse() {
        String hostInitiator = "iqn.1993-08.org.debian:01:host1";
        String svmName = "svm1";
        String accessGroupName = "igroup1";

        Igroup igroup = new Igroup();
        igroup.setName(accessGroupName);
        igroup.setInitiators(null);

        // Execute
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(hostInitiator, svmName, igroup);

        // Verify
        assertFalse(result);
    }

    // ============= Additional Test Cases for Complete Coverage =============

    @Test
    void testCreateCloudStackVolume_NullLun_ThrowsException() {
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(null);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.createCloudStackVolume(request));
    }

    @Test
    void testCreateCloudStackVolume_EmptyResponse_ThrowsException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        OntapResponse<Lun> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(emptyResponse);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createCloudStackVolume(request));
        }
    }


    @Test
    void testCreateCloudStackVolume_IncompleteLunMissingName_ThrowsException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun incomplete = new Lun();
        incomplete.setUuid("lun-uuid-123");
        // name intentionally null
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(incomplete));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);

            CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createCloudStackVolume(request));
            assertTrue(ex.getMessage().contains("incomplete LUN"));
        }
    }

    @Test
    void testCreateCloudStackVolume_IncompleteLunMissingUuid_ThrowsException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun incomplete = new Lun();
        incomplete.setName("/vol/vol1/lun1");
        // uuid intentionally null
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(incomplete));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.createCloudStackVolume(request));
        }
    }

    @Test
    void testCloneCloudStackVolume_IncompleteLunMissingUuid_ThrowsException() {
        Lun.Source source = new Lun.Source();
        source.setUuid("source-lun-uuid");
        Lun.Clone clone = new Lun.Clone();
        clone.setSource(source);
        Lun lun = new Lun();
        lun.setName("/vol/vol1/cloned");
        lun.setClone(clone);

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun incomplete = new Lun();
        incomplete.setName("/vol/vol1/cloned");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(incomplete));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);

            assertThrows(CloudRuntimeException.class,
                    () -> unifiedSANStrategy.cloneCloudStackVolume(request));
        }
    }

    @Test
    void testCreateCloudStackVolume_NullResponse_ThrowsException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(null);

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.createCloudStackVolume(request));
        }
    }

    @Test
    void testDeleteCloudStackVolume_NullRequest_ThrowsException() {
        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.deleteCloudStackVolume(null));
    }

    @Test
    void testDeleteCloudStackVolume_NullLun_ThrowsException() {
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(null);

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.deleteCloudStackVolume(request));
    }

    @Test
    void testDeleteCloudStackVolume_FeignException_ThrowsCloudRuntimeException() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        lun.setUuid("lun-uuid-123");
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(500);
        when(feignException.getMessage()).thenReturn("Internal server error");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(feignException).when(sanFeignClient).deleteLun(eq(authHeader), eq("lun-uuid-123"), anyMap());

            assertThrows(CloudRuntimeException.class,
                () -> unifiedSANStrategy.deleteCloudStackVolume(request));
        }
    }

    @Test
    void testGetCloudStackVolume_FeignException404_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            CloudStackVolume result = unifiedSANStrategy.getCloudStackVolume(values);

            assertNull(result);
        }
    }

    @Test
    void testGetCloudStackVolume_EmptyResponse_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "/vol/vol1/lun1");

        OntapResponse<Lun> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunResponse(eq(authHeader), anyMap())).thenReturn(emptyResponse);

            CloudStackVolume result = unifiedSANStrategy.getCloudStackVolume(values);

            assertNull(result);
        }
    }

    @Test
    void testGetAccessGroup_FeignException404_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "igroup1");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            AccessGroup result = unifiedSANStrategy.getAccessGroup(values);

            assertNull(result);
        }
    }

    @Test
    void testGetAccessGroup_EmptyResponse_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.NAME, "igroup1");

        OntapResponse<Igroup> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenReturn(emptyResponse);

            AccessGroup result = unifiedSANStrategy.getAccessGroup(values);

            assertNull(result);
        }
    }

    @Test
    void testEnableLogicalAccess_EmptySvmName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testEnableLogicalAccess_EmptyLunName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testEnableLogicalAccess_EmptyIgroupName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.enableLogicalAccess(values));
    }

    @Test
    void testDisableLogicalAccess_EmptyLunUuid_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.disableLogicalAccess(values));
    }

    @Test
    void testDisableLogicalAccess_EmptyIgroupUuid_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.disableLogicalAccess(values));
    }

    @Test
    void testDisableLogicalAccess_FeignException404_SkipsDeletion() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.LUN_DOT_UUID, "lun-uuid-123");
        values.put(OntapStorageConstants.IGROUP_DOT_UUID, "igroup-uuid-123");

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            doThrow(feignException).when(sanFeignClient).deleteLunMap(eq(authHeader), eq("lun-uuid-123"), eq("igroup-uuid-123"));

            // Should not throw exception for 404
            assertDoesNotThrow(() -> unifiedSANStrategy.disableLogicalAccess(values));
        }
    }

    @Test
    void testGetLogicalAccess_MissingLunName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getLogicalAccess(values));
    }

    @Test
    void testGetLogicalAccess_MissingIgroupName_ThrowsException() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");

        assertThrows(CloudRuntimeException.class,
            () -> unifiedSANStrategy.getLogicalAccess(values));
    }

    @Test
    void testGetLogicalAccess_EmptyResponse_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        OntapResponse<LunMap> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap())).thenReturn(emptyResponse);

            String result = unifiedSANStrategy.getLogicalAccess(values);

            assertNull(result);
        }
    }

    @Test
    void testGetLogicalAccess_ExceptionThrown_ReturnsNull() {
        Map<String, String> values = new HashMap<>();
        values.put(OntapStorageConstants.SVM_DOT_NAME, "svm1");
        values.put(OntapStorageConstants.LUN_DOT_NAME, "/vol/vol1/lun1");
        values.put(OntapStorageConstants.IGROUP_DOT_NAME, "igroup1");

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap()))
                    .thenThrow(new RuntimeException("Connection failed"));

            String result = unifiedSANStrategy.getLogicalAccess(values);

            assertNull(result);
        }
    }

    @Test
    void testValidateInitiatorInAccessGroup_NullInitiator_ReturnsFalse() {
        Igroup igroup = new Igroup();
        igroup.setName("igroup1");
        boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(null, "svm1", igroup);
        assertFalse(result);
    }

    @Test
    void testValidateInitiatorInAccessGroup_AccessGroupNotFound_ReturnsFalse() {
        String hostInitiator = "iqn.1993-08.org.debian:01:host1";
        String svmName = "svm1";

        Igroup igroup = new Igroup();
        igroup.setName("igroup1");
        igroup.setInitiators(null);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            boolean result = unifiedSANStrategy.validateInitiatorInAccessGroup(hostInitiator, svmName, igroup);

            assertFalse(result);
        }
    }

    @Test
    void testDeleteAccessGroup_FeignException404_SkipsDeletion() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        FeignException feignException = mock(FeignException.class);
        when(feignException.status()).thenReturn(404);

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenThrow(feignException);

            // Should not throw exception for 404
            assertDoesNotThrow(() -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
        }
    }

    @Test
    void testDeleteAccessGroup_NotFoundInResponse_SkipsDeletion() {
        AccessGroup accessGroup = new AccessGroup();
        accessGroup.setStoragePoolId(1L);
        List<HostVO> hosts = new ArrayList<>();
        HostVO host1 = mock(HostVO.class);
        when(host1.getUuid()).thenReturn("host1");
        hosts.add(host1);
        accessGroup.setHostsToConnect(hosts);

        OntapResponse<Igroup> emptyResponse = new OntapResponse<>();
        emptyResponse.setRecords(new ArrayList<>());

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            utilityMock.when(() -> OntapStorageUtils.getIgroupName("svm1", "host1"))
                    .thenReturn("igroup1");

            when(sanFeignClient.getIgroupResponse(eq(authHeader), anyMap())).thenReturn(emptyResponse);

            // Should not throw exception when not found
            assertDoesNotThrow(() -> unifiedSANStrategy.deleteAccessGroup(accessGroup));
        }
    }

    @Test
    void testEnsureLunMapped_ExistingMapping_ReturnsExistingNumber() {
        // Setup
        String svmName = "svm1";
        String lunName = "/vol/vol1/lun1";
        String accessGroupName = "igroup1";

        LunMap lunMap = new LunMap();
        lunMap.setLogicalUnitNumber(3);

        OntapResponse<LunMap> response = new OntapResponse<>();
        response.setRecords(List.of(lunMap));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);

            when(sanFeignClient.getLunMapResponse(eq(authHeader), anyMap())).thenReturn(response);

            // Execute
            String result = unifiedSANStrategy.ensureLunMapped(svmName, lunName, accessGroupName);

            // Verify
            assertEquals("3", result);
            // Verify createLunMap was NOT called
            verify(sanFeignClient, never()).createLunMap(any(), anyBoolean(), any(LunMap.class));
        }
    }

    @Test
    void testCreateCloudStackVolume_PassesQosPolicyOnLunCreate() {
        Lun lun = new Lun();
        lun.setName("/vol/vol1/lun1");
        VolumeQosPolicy qosPolicy = new VolumeQosPolicy();
        qosPolicy.setName("cs_100_to200_iops_svm1");
        lun.setQosPolicy(qosPolicy);
        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);

        Lun createdLun = new Lun();
        createdLun.setName("/vol/vol1/lun1");
        createdLun.setUuid("lun-uuid-123");
        OntapResponse<Lun> response = new OntapResponse<>();
        response.setRecords(List.of(createdLun));

        try (MockedStatic<OntapStorageUtils> utilityMock = mockStatic(OntapStorageUtils.class)) {
            utilityMock.when(() -> OntapStorageUtils.generateAuthHeader("admin", "password"))
                    .thenReturn(authHeader);
            when(sanFeignClient.createLun(eq(authHeader), eq(true), any(Lun.class)))
                    .thenReturn(response);

            unifiedSANStrategy.createCloudStackVolume(request);

            ArgumentCaptor<Lun> lunCaptor = ArgumentCaptor.forClass(Lun.class);
            verify(sanFeignClient).createLun(eq(authHeader), eq(true), lunCaptor.capture());
            assertNotNull(lunCaptor.getValue().getQosPolicy());
            assertEquals("cs_100_to200_iops_svm1", lunCaptor.getValue().getQosPolicy().getName());
        }
    }
}
