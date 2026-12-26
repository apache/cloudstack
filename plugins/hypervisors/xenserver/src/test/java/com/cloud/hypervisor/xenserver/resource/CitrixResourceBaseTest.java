/*
 * Copyright 2015 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.cloud.hypervisor.xenserver.resource;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Vector;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.to.DataStoreTO;
import com.trilead.ssh2.SFTPException;
import com.trilead.ssh2.SFTPv3Client;
import com.trilead.ssh2.SFTPv3DirectoryEntry;
import com.trilead.ssh2.SFTPv3FileAttributes;
import org.apache.cloudstack.storage.command.browser.ListDataStoreObjectsAnswer;
import org.apache.cloudstack.storage.command.browser.ListDataStoreObjectsCommand;
import org.apache.xmlrpc.XmlRpcException;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;
import com.xensource.xenapi.VDI;
import java.util.Collections;
import java.util.Arrays;
import org.junit.runner.RunWith;
import org.mockito.BDDMockito;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;

import com.cloud.agent.api.StartupStorageCommand;
import com.cloud.agent.api.StoragePoolInfo;
import com.cloud.hypervisor.xenserver.resource.CitrixResourceBase.SRType;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.Storage.StorageResourceType;
import com.cloud.template.TemplateManager;
import com.cloud.utils.ExecutionResult;
import com.cloud.utils.StringUtils;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import com.xensource.xenapi.Connection;
import com.xensource.xenapi.Host;
import com.xensource.xenapi.Host.Record;
import com.xensource.xenapi.Network;
import com.xensource.xenapi.PBD;
import com.xensource.xenapi.PIF;
import com.xensource.xenapi.SR;
import com.xensource.xenapi.Types.XenAPIException;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import static com.cloud.hypervisor.xenserver.resource.CitrixResourceBase.PLATFORM_CORES_PER_SOCKET_KEY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.doReturn;

@RunWith(MockitoJUnitRunner.class)
public class CitrixResourceBaseTest {

    @Spy
    protected CitrixResourceBase citrixResourceBase = new CitrixResourceBase() {
        @Override
        protected String getPatchFilePath() {
            return null;
        }
    };

    @Mock
    private Connection connectionMock;
    @Mock
    private Host hostMock;
    @Mock
    private Record hostRecordMock;

    private String hostUuidMock = "hostUuidMock";

    private static final String platformString = "device-model:qemu-upstream-compat;vga:std;videoram:8;apic:true;viridian:false;timeoffset:0;pae:true;acpi:1;hpet:true;secureboot:false;nx:true";

    final static long[] vpcStats = {1L, 2L};
    final static long[] networkStats = {3L, 4L};
    final static long[] lbStats = {5L};
    final static String privateIp = "192.168.1.1";
    final static String publicIp = "10.10.10.10";
    final static Integer port = 8080;

    MockedStatic<Host> hostMocked;

    @Before
    public void beforeTest() throws XenAPIException, XmlRpcException {
        citrixResourceBase._host.setUuid(hostUuidMock);

        hostMocked = Mockito.mockStatic(Host.class);
        hostMocked.when(() -> Host.getByUuid(connectionMock, hostUuidMock)).thenReturn(hostMock);

        hostRecordMock.softwareVersion = new HashMap<>();
        Mockito.when(hostMock.getRecord(connectionMock)).thenReturn(hostRecordMock);

    }

    @Ignore
    public void testGetPathFilesException() {
        String patch = citrixResourceBase.getPatchFilePath();

        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class)) {
            Mockito.when(Script.findScript("", patch)).thenReturn(null);

            citrixResourceBase.getPatchFiles();
        }
    }

    @Ignore
    public void testGetPathFilesListReturned() {
        String patch = citrixResourceBase.getPatchFilePath();

        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class)) {
            Mockito.when(Script.findScript("", patch)).thenReturn(patch);

            File expected = new File(patch);
            String pathExpected = expected.getAbsolutePath();

            List<File> files = citrixResourceBase.getPatchFiles();
            String receivedPath = files.get(0).getAbsolutePath();
            Assert.assertEquals(receivedPath, pathExpected);
        }
    }

    @After
    public void tearDown() throws Exception {
        hostMocked.close();
    }

    @Test
    public void testGetGuestOsTypeNull() {
        String platformEmulator = null;

        String expected = "Other install media";
        String guestOsType = citrixResourceBase.getGuestOsType(platformEmulator);
        Assert.assertEquals(expected, guestOsType);
    }

    @Test
    public void testGetGuestOsTypeEmpty() {
        String platformEmulator = "";

        String expected = "Other install media";
        String guestOsType = citrixResourceBase.getGuestOsType(platformEmulator);
        Assert.assertEquals(expected, guestOsType);
    }

    @Test
    public void testGetGuestOsTypeBlank() {
        String platformEmulator = "    ";

        String expected = "Other install media";
        String guestOsType = citrixResourceBase.getGuestOsType(platformEmulator);
        Assert.assertEquals(expected, guestOsType);
    }

    @Test
    public void testGetGuestOsTypeOther() {
        String platformEmulator = "My Own Linux Distribution Y.M (64-bit)";

        String guestOsType = citrixResourceBase.getGuestOsType(platformEmulator);
        Assert.assertEquals(platformEmulator, guestOsType);
    }

    @Test
    public void actualIsoTemplateTestXcpHots() throws XenAPIException, XmlRpcException {
        hostRecordMock.softwareVersion.put("product_brand", "XCP");
        hostRecordMock.softwareVersion.put("product_version", "1.0");

        String returnedIsoTemplateName = citrixResourceBase.getActualIsoTemplate(connectionMock);

        Assert.assertEquals(TemplateManager.XS_TOOLS_ISO, returnedIsoTemplateName);
    }

    @Test
    public void actualIsoTemplateTestXenServerBefore70() throws XenAPIException, XmlRpcException {
        hostRecordMock.softwareVersion.put("product_brand", "XenServer");
        hostRecordMock.softwareVersion.put("product_version", "6.0");

        String returnedIsoTemplateName = citrixResourceBase.getActualIsoTemplate(connectionMock);

        Assert.assertEquals(TemplateManager.XS_TOOLS_ISO, returnedIsoTemplateName);
    }

    @Test
    public void actualIsoTemplateTestXenServer70() throws XenAPIException, XmlRpcException {
        hostRecordMock.softwareVersion.put("product_brand", "XenServer");
        hostRecordMock.softwareVersion.put("product_version", "7.0");

        String returnedIsoTemplateName = citrixResourceBase.getActualIsoTemplate(connectionMock);

        Assert.assertEquals(CitrixResourceBase.XS_TOOLS_ISO_AFTER_70, returnedIsoTemplateName);
    }

    @Test
    public void actualIsoTemplateTestXenServer71() throws XenAPIException, XmlRpcException {
        hostRecordMock.softwareVersion.put("product_brand", "XenServer");
        hostRecordMock.softwareVersion.put("product_version", "7.1");

        String returnedIsoTemplateName = citrixResourceBase.getActualIsoTemplate(connectionMock);

        Assert.assertEquals(CitrixResourceBase.XS_TOOLS_ISO_AFTER_70, returnedIsoTemplateName);
    }

    @Test
    public void getAllLocalSrForTypeTest() throws Exception {
        String mockHostUuid = "hostUuid";
        citrixResourceBase._host.setUuid(mockHostUuid);

        Connection connectionMock = Mockito.mock(Connection.class);

        SR srExtShared = Mockito.mock(SR.class);
        SR srExtNonShared = Mockito.mock(SR.class);

        List<SR> expectedListOfSrs = new ArrayList<>();
        expectedListOfSrs.add(srExtNonShared);

        Set<PBD> pbds = new HashSet<>();
        PBD pbdMock = Mockito.mock(PBD.class);
        Host hostMock = Mockito.mock(Host.class);
        Mockito.when(hostMock.getUuid(connectionMock)).thenReturn(mockHostUuid);
        Mockito.when(hostMock.toWireString()).thenReturn(mockHostUuid);

        Mockito.when(pbdMock.getHost(connectionMock)).thenReturn(hostMock);
        pbds.add(pbdMock);

        SR.Record srExtSharedRecord = Mockito.mock(SR.Record.class);
        srExtSharedRecord.type = "EXT";
        srExtSharedRecord.shared = true;
        srExtSharedRecord.PBDs = pbds;

        SR.Record srExtNonSharedRecord = Mockito.mock(SR.Record.class);
        srExtNonSharedRecord.type = "EXT";
        srExtNonSharedRecord.shared = false;
        srExtNonSharedRecord.PBDs = pbds;

        Map<SR, SR.Record> mapOfSrsRecords = new HashMap<>();
        mapOfSrsRecords.put(srExtShared, srExtSharedRecord);
        mapOfSrsRecords.put(srExtNonShared, srExtNonSharedRecord);
        try (MockedStatic<SR> ignored = Mockito.mockStatic(SR.class)) {
            BDDMockito.given(SR.getAllRecords(connectionMock)).willReturn(mapOfSrsRecords);

            List<SR> allLocalSrForType = citrixResourceBase.getAllLocalSrForType(connectionMock, SRType.EXT);

            Assert.assertEquals(expectedListOfSrs.size(), allLocalSrForType.size());
            Assert.assertEquals(expectedListOfSrs.get(0), allLocalSrForType.get(0));
        }
    }

    @Test
    public void getAllLocalSrForTypeNoSrsFoundTest() throws XenAPIException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);
        List<SR> allLocalSrForType = citrixResourceBase.getAllLocalSrForType(connectionMock, SRType.EXT);
        Assert.assertTrue(allLocalSrForType.isEmpty());
    }

    @Test
    public void getAllLocalSrsTest() throws XenAPIException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);
        SR sr1 = Mockito.mock(SR.class);
        List<SR> srsExt = new ArrayList<>();
        srsExt.add(sr1);

        SR sr2 = Mockito.mock(SR.class);
        List<SR> srsLvm = new ArrayList<>();
        srsLvm.add(sr2);

        Mockito.doReturn(srsExt).when(citrixResourceBase).getAllLocalSrForType(connectionMock, SRType.EXT);
        Mockito.doReturn(srsLvm).when(citrixResourceBase).getAllLocalSrForType(connectionMock, SRType.LVM);

        List<SR> allLocalSrs = citrixResourceBase.getAllLocalSrs(connectionMock);

        Assert.assertEquals(srsExt.size() + srsLvm.size(), allLocalSrs.size());
        Assert.assertEquals(srsExt.get(0), allLocalSrs.get(1));
        Assert.assertEquals(srsLvm.get(0), allLocalSrs.get(0));

        InOrder inOrder = Mockito.inOrder(citrixResourceBase);
        inOrder.verify(citrixResourceBase).getAllLocalSrForType(connectionMock, SRType.LVM);
        inOrder.verify(citrixResourceBase).getAllLocalSrForType(connectionMock, SRType.EXT);
    }

    @Test
    public void createStoragePoolInfoTest() throws XenAPIException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);
        Host hostMock = Mockito.mock(Host.class);
        SR srMock = Mockito.mock(SR.class);

        String hostAddress = "hostAddress";
        Mockito.when(hostMock.getAddress(connectionMock)).thenReturn(hostAddress);

        String hostUuid = "hostUuid";
        citrixResourceBase._host.setUuid(hostUuid);

        Mockito.when(Host.getByUuid(connectionMock, hostUuid)).thenReturn(hostMock);
        String srType = "ext";
        String srUuid = "srUuid";
        long srPhysicalSize = 100l;
        long physicalUtilization = 10l;

        Mockito.when(srMock.getPhysicalSize(connectionMock)).thenReturn(srPhysicalSize);
        Mockito.when(srMock.getUuid(connectionMock)).thenReturn(srUuid);
        Mockito.when(srMock.getPhysicalUtilisation(connectionMock)).thenReturn(physicalUtilization);
        Mockito.when(srMock.getType(connectionMock)).thenReturn(srType);

        StoragePoolInfo storagePoolInfo = citrixResourceBase.createStoragePoolInfo(connectionMock, srMock);

        Assert.assertEquals(srUuid, storagePoolInfo.getUuid());
        Assert.assertEquals(hostAddress, storagePoolInfo.getHost());
        Assert.assertEquals(srType.toUpperCase(), storagePoolInfo.getHostPath());
        Assert.assertEquals(srType.toUpperCase(), storagePoolInfo.getLocalPath());
        Assert.assertEquals(StoragePoolType.EXT, storagePoolInfo.getPoolType());
        Assert.assertEquals(srPhysicalSize, storagePoolInfo.getCapacityBytes());
        Assert.assertEquals(srPhysicalSize - physicalUtilization, storagePoolInfo.getAvailableBytes());
    }

    @Test
    public void configureStorageNameAndDescriptionTest() throws XenAPIException, XmlRpcException {
        String nameFormat = "Cloud Stack Local (%s) Storage Pool for %s";

        String hostUuid = "hostUuid";
        citrixResourceBase._host.setUuid(hostUuid);

        Connection connectionMock = Mockito.mock(Connection.class);
        SR srMock = Mockito.mock(SR.class);

        String srUuid = "srUuid";
        String srType = "ext";
        String expectedNameDescription = String.format(nameFormat, srType, hostUuid);

        Mockito.when(srMock.getUuid(connectionMock)).thenReturn(srUuid);
        Mockito.when(srMock.getType(connectionMock)).thenReturn(srType);

        Mockito.doNothing().when(srMock).setNameLabel(connectionMock, srUuid);
        Mockito.doNothing().when(srMock).setNameDescription(connectionMock, expectedNameDescription);

        citrixResourceBase.configureStorageNameAndDescription(connectionMock, srMock);

        Mockito.verify(srMock).setNameLabel(connectionMock, srUuid);
        Mockito.verify(srMock).setNameDescription(connectionMock, expectedNameDescription);
    }

    @Test
    public void createStartUpStorageCommandTest() throws XenAPIException, XmlRpcException {
        String hostUuid = "hostUUid";
        citrixResourceBase._host.setUuid(hostUuid);
        citrixResourceBase._dcId = 1;

        Connection connectionMock = Mockito.mock(Connection.class);
        SR srMock = Mockito.mock(SR.class);

        StoragePoolInfo storagePoolInfoMock = Mockito.mock(StoragePoolInfo.class);

        Mockito.doNothing().when(citrixResourceBase).configureStorageNameAndDescription(connectionMock, srMock);
        Mockito.doReturn(storagePoolInfoMock).when(citrixResourceBase).createStoragePoolInfo(connectionMock, srMock);

        StartupStorageCommand startUpStorageCommand = citrixResourceBase.createStartUpStorageCommand(connectionMock, srMock);

        Assert.assertEquals(hostUuid, startUpStorageCommand.getGuid());
        Assert.assertEquals(storagePoolInfoMock, startUpStorageCommand.getPoolInfo());
        Assert.assertEquals(citrixResourceBase._dcId + "", startUpStorageCommand.getDataCenter());
        Assert.assertEquals(StorageResourceType.STORAGE_POOL, startUpStorageCommand.getResourceType());
    }

    @Test
    public void initializeLocalSrTest() throws XenAPIException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);

        List<SR> srsMocks = new ArrayList<>();
        SR srMock1 = Mockito.mock(SR.class);
        SR srMock2 = Mockito.mock(SR.class);

        Mockito.when(srMock1.getPhysicalSize(connectionMock)).thenReturn(0l);
        Mockito.when(srMock2.getPhysicalSize(connectionMock)).thenReturn(100l);
        srsMocks.add(srMock1);
        srsMocks.add(srMock2);

        Mockito.doReturn(srsMocks).when(citrixResourceBase).getAllLocalSrs(connectionMock);

        StartupStorageCommand startupStorageCommandMock = Mockito.mock(StartupStorageCommand.class);
        Mockito.doReturn(startupStorageCommandMock).when(citrixResourceBase).createStartUpStorageCommand(Mockito.eq(connectionMock), Mockito.any(SR.class));

        List<StartupStorageCommand> startUpCommandsForLocalStorage = citrixResourceBase.initializeLocalSrs(connectionMock);

        Mockito.verify(citrixResourceBase, Mockito.times(0)).createStartUpStorageCommand(connectionMock, srMock1);
        Mockito.verify(citrixResourceBase, Mockito.times(1)).createStartUpStorageCommand(connectionMock, srMock2);

        Assert.assertEquals(1, startUpCommandsForLocalStorage.size());
    }

    @Test
    public void syncPlatformAndCoresPerSocketSettingsEmptyCoresPerSocket() {
        String coresPerSocket = null;
        Map<String, String> platform = Mockito.mock(Map.class);
        citrixResourceBase.syncPlatformAndCoresPerSocketSettings(coresPerSocket, platform);
        Mockito.verify(platform, Mockito.never()).put(Mockito.any(), Mockito.any());
        Mockito.verify(platform, Mockito.never()).remove(Mockito.any());
    }

    @Test
    public void syncPlatformAndCoresPerSocketSettingsEmptyCoresPerSocketOnPlatform() {
        String coresPerSocket = "2";
        Map<String, String> platform = StringUtils.stringToMap(platformString);
        citrixResourceBase.syncPlatformAndCoresPerSocketSettings(coresPerSocket, platform);
        Assert.assertTrue(platform.containsKey(PLATFORM_CORES_PER_SOCKET_KEY));
        Assert.assertEquals(coresPerSocket, platform.get(PLATFORM_CORES_PER_SOCKET_KEY));
    }

    @Test
    public void syncPlatformAndCoresPerSocketSettingsUpdateCoresPerSocketOnPlatform() {
        String coresPerSocket = "2";
        String platformStr = platformString + "," + PLATFORM_CORES_PER_SOCKET_KEY + ":3";
        Map<String, String> platform = StringUtils.stringToMap(platformStr);
        citrixResourceBase.syncPlatformAndCoresPerSocketSettings(coresPerSocket, platform);
        Assert.assertTrue(platform.containsKey(PLATFORM_CORES_PER_SOCKET_KEY));
        Assert.assertEquals(coresPerSocket, platform.get(PLATFORM_CORES_PER_SOCKET_KEY));
    }

    @Test
    public void testGetStatsForVpcStats() {
        CitrixResourceBase citrixResourceBaseSpy = Mockito.spy(CitrixResourceBase.class);

        String args = " -l " + publicIp + " -g";
        ExecutionResult executionResult = new ExecutionResult(true, vpcStats[0] + ":" + vpcStats[1]);
        doReturn(executionResult).when(citrixResourceBaseSpy).executeInVR(privateIp, "vpc_netusage.sh", args);

        long[] stats = citrixResourceBaseSpy.getVPCNetworkStats(privateIp, publicIp);
        assertEquals(2, stats.length);
        assertEquals(vpcStats[0], stats[0]);
        assertEquals(vpcStats[1], stats[1]);
    }

    @Test
    public void testGetStatsForNetworkStats() {
        CitrixResourceBase citrixResourceBaseSpy = Mockito.spy(CitrixResourceBase.class);
        Connection connection = Mockito.mock(Connection.class);

        doReturn(networkStats[0] + ":" + networkStats[1]).when(citrixResourceBaseSpy).networkUsage(Mockito.any(Connection.class),
                Mockito.eq(privateIp), Mockito.eq("get"), Mockito.any(), Mockito.eq(publicIp));

        long[] stats = citrixResourceBaseSpy.getNetworkStats(connection, privateIp, publicIp);
        assertEquals(2, stats.length);
        assertEquals(networkStats[0], stats[0]);
        assertEquals(networkStats[1], stats[1]);
    }

    @Test
    public void testGetStatsForLbStats() {
        CitrixResourceBase citrixResourceBaseSpy = Mockito.spy(CitrixResourceBase.class);

        String args = publicIp + " " + port;
        ExecutionResult executionResult = new ExecutionResult(true, String.valueOf(lbStats[0]));
        doReturn(executionResult).when(citrixResourceBaseSpy).executeInVR(privateIp, "get_haproxy_stats.sh", args);

        long[] stats = citrixResourceBaseSpy.getNetworkLbStats(privateIp, publicIp, port);

        assertEquals(1, stats.length);
        assertEquals(lbStats[0], stats[0]);
    }

    @Test
    public void testNetworkUsage() {
        CitrixResourceBase citrixResourceBaseSpy = Mockito.spy(CitrixResourceBase.class);

        String result = citrixResourceBaseSpy.networkUsage(connectionMock, null, "get", null);
        Assert.assertEquals("0:0", result);

        result = citrixResourceBaseSpy.networkUsage(connectionMock, null, "put", null);
        Assert.assertNull(result);
    }

    @Test
    public void testListFilesAtPath() throws IOException, XmlRpcException {
        SR srMock = Mockito.mock(SR.class);
        SFTPv3FileAttributes fileAttributesMock = Mockito.mock(SFTPv3FileAttributes.class);
        SFTPv3DirectoryEntry directoryEntryMock = Mockito.mock(SFTPv3DirectoryEntry.class);
        Vector fileListMock = new Vector();
        for (int i=0; i < 16; ++i) {
            fileListMock.add(directoryEntryMock);
        }

        ListDataStoreObjectsCommand command = Mockito.mock(ListDataStoreObjectsCommand.class);
        DataStoreTO store = Mockito.mock(DataStoreTO.class);
        Mockito.when(command.getStore()).thenReturn(store);
        Mockito.when(store.getUuid()).thenReturn("storeUuid");
        Mockito.when(command.getStartIndex()).thenReturn(0);
        Mockito.when(command.getPageSize()).thenReturn(10);
        Mockito.when(command.getPath()).thenReturn("/path/to/files");

        Mockito.doReturn(connectionMock).when(citrixResourceBase).getConnection();
        Mockito.doReturn(srMock).when(citrixResourceBase).getStorageRepository(connectionMock, "storeUuid");
        ReflectionTestUtils.setField(directoryEntryMock, "filename", "file1");
        ReflectionTestUtils.setField(directoryEntryMock, "attributes", fileAttributesMock);
        Mockito.when(fileAttributesMock.isDirectory()).thenReturn(false);
        ReflectionTestUtils.setField(fileAttributesMock, "size", 1024L);
        ReflectionTestUtils.setField(fileAttributesMock, "mtime", 123456789L);

        Answer answer;
        try (MockedConstruction<com.trilead.ssh2.Connection> ignored = Mockito.mockConstruction(com.trilead.ssh2.Connection.class, (mock, context) -> {
            Mockito.when(mock.authenticateWithPassword(Mockito.any(), Mockito.any())).thenReturn(true);
            Mockito.when(mock.connect(null, 60000, 60000)).thenReturn(null);
        }); MockedConstruction<SFTPv3Client> ignored2 = Mockito.mockConstruction(SFTPv3Client.class, (mock, context) -> {
            Mockito.when(mock._stat(Mockito.anyString())).thenReturn(fileAttributesMock);
            Mockito.when(mock.ls(Mockito.anyString())).thenReturn(fileListMock);
        })) {

            answer = citrixResourceBase.listFilesAtPath(command);
        }

        Assert.assertTrue(answer instanceof ListDataStoreObjectsAnswer);
        ListDataStoreObjectsAnswer listAnswer = (ListDataStoreObjectsAnswer) answer;
        Assert.assertTrue(listAnswer.isPathExists());
        Assert.assertEquals(14, listAnswer.getCount());
        Assert.assertEquals("file1", listAnswer.getNames().get(0));
        Assert.assertEquals("/path/to/files/file1", listAnswer.getPaths().get(0));
        Assert.assertFalse(listAnswer.getIsDirs().get(0));
        Assert.assertEquals(1024L, listAnswer.getSizes().get(0).longValue());
        Assert.assertEquals(123456789000L, listAnswer.getLastModified().get(0).longValue());
    }

    @Test
    public void testListFilesAtPathWithNonExistentPath() throws IOException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);
        SR srMock = Mockito.mock(SR.class);

        ListDataStoreObjectsCommand command = Mockito.mock(ListDataStoreObjectsCommand.class);
        DataStoreTO store = Mockito.mock(DataStoreTO.class);
        Mockito.when(command.getStore()).thenReturn(store);
        Mockito.when(store.getUuid()).thenReturn("storeUuid");
        Mockito.when(command.getStartIndex()).thenReturn(0);
        Mockito.when(command.getPageSize()).thenReturn(10);
        Mockito.when(command.getPath()).thenReturn("/path/to/non/existent/files");

        Mockito.doReturn(connectionMock).when(citrixResourceBase).getConnection();
        Mockito.doReturn(srMock).when(citrixResourceBase).getStorageRepository(connectionMock, "storeUuid");

        Answer answer;
        try (MockedConstruction<com.trilead.ssh2.Connection> ignored = Mockito.mockConstruction(com.trilead.ssh2.Connection.class, (mock, context) -> {
            Mockito.when(mock.authenticateWithPassword(Mockito.any(), Mockito.any())).thenReturn(true);
            Mockito.when(mock.connect(null, 60000, 60000)).thenReturn(null);
        }); MockedConstruction<SFTPv3Client> ignored2 = Mockito.mockConstruction(SFTPv3Client.class, (mock, context) -> {
            Mockito.when(mock._stat(Mockito.anyString())).thenReturn(null);
        })) {

            answer = citrixResourceBase.listFilesAtPath(command);
        }

        Assert.assertTrue(answer instanceof ListDataStoreObjectsAnswer);
        ListDataStoreObjectsAnswer listAnswer = (ListDataStoreObjectsAnswer) answer;
        Assert.assertFalse(listAnswer.isPathExists());
        Assert.assertEquals(0, listAnswer.getCount());
        Assert.assertEquals(0, listAnswer.getNames().size());
        Assert.assertEquals(0, listAnswer.getPaths().size());
        Assert.assertEquals(0, listAnswer.getIsDirs().size());
        Assert.assertEquals(0, listAnswer.getSizes().size());
        Assert.assertEquals(0, listAnswer.getLastModified().size());
    }

    @Test
    public void testListFilesAtPathWithFile() throws IOException, XmlRpcException {
        Connection connectionMock = Mockito.mock(Connection.class);
        SR srMock = Mockito.mock(SR.class);
        SFTPv3FileAttributes fileAttributesMock = Mockito.mock(SFTPv3FileAttributes.class);
        Vector fileListMock = new Vector();
        fileListMock.add(fileAttributesMock);

        ListDataStoreObjectsCommand command = Mockito.mock(ListDataStoreObjectsCommand.class);
        DataStoreTO store = Mockito.mock(DataStoreTO.class);
        Mockito.when(command.getStore()).thenReturn(store);
        Mockito.when(store.getUuid()).thenReturn("storeUuid");
        Mockito.when(command.getStartIndex()).thenReturn(0);
        Mockito.when(command.getPageSize()).thenReturn(10);
        Mockito.when(command.getPath()).thenReturn("/path/to/file");

        Mockito.doReturn(connectionMock).when(citrixResourceBase).getConnection();
        Mockito.doReturn(srMock).when(citrixResourceBase).getStorageRepository(connectionMock, "storeUuid");
        ReflectionTestUtils.setField(fileAttributesMock, "size", 1024L);
        ReflectionTestUtils.setField(fileAttributesMock, "mtime", 123456789L);

        Answer answer;
        try (MockedConstruction<com.trilead.ssh2.Connection> ignored = Mockito.mockConstruction(com.trilead.ssh2.Connection.class, (mock, context) -> {
            Mockito.when(mock.authenticateWithPassword(Mockito.any(), Mockito.any())).thenReturn(true);
            Mockito.when(mock.connect(null, 60000, 60000)).thenReturn(null);
        }); MockedConstruction<SFTPv3Client> ignored2 = Mockito.mockConstruction(SFTPv3Client.class, (mock, context) -> {
            Mockito.when(mock._stat(Mockito.anyString())).thenReturn(fileAttributesMock);
            Mockito.when(mock.ls(Mockito.anyString())).thenThrow(Mockito.mock(SFTPException.class));
        })) {

            answer = citrixResourceBase.listFilesAtPath(command);
        }

        Assert.assertTrue(answer instanceof ListDataStoreObjectsAnswer);
        ListDataStoreObjectsAnswer listAnswer = (ListDataStoreObjectsAnswer) answer;
        Assert.assertTrue(listAnswer.isPathExists());
        Assert.assertEquals(1, listAnswer.getCount());
        Assert.assertEquals("file", listAnswer.getNames().get(0));
        Assert.assertEquals("/path/to/file", listAnswer.getPaths().get(0));
        Assert.assertFalse(listAnswer.getIsDirs().get(0));
        Assert.assertEquals(1024L, listAnswer.getSizes().get(0).longValue());
        Assert.assertEquals(123456789000L, listAnswer.getLastModified().get(0).longValue());
    }

    private void mockSoftwareVersion(String key, String version) throws XenAPIException, XmlRpcException {
        Map<String, String> softwareVersion = new HashMap<>();
        softwareVersion.put(key, version);
        Mockito.when(hostMock.getSoftwareVersion(connectionMock)).thenReturn(softwareVersion);
    }

    private void mockProductVersion(String version) throws XenAPIException, XmlRpcException {
        mockSoftwareVersion("product_version", version);
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTestBlankVersion() throws XenAPIException, XmlRpcException {
        mockProductVersion("");
        Assert.assertFalse(citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
        mockProductVersion(" ");
        Assert.assertFalse(citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTestBefore8() throws XenAPIException, XmlRpcException {
        for (String version : new String[] {"6.5.0", "7.1.2", "7.6.0"}) {
            mockProductVersion(version);
            Assert.assertFalse(version, citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
        }
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTest8AndLater() throws XenAPIException, XmlRpcException {
        for (String version : new String[] {"8.0", "8.0.0", "8.2.1", "8.3.0", "8.4.0"}) {
            mockProductVersion(version);
            Assert.assertTrue(version, citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
        }
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTestPlatformVersionFallback() throws XenAPIException, XmlRpcException {
        mockSoftwareVersion("platform_version", "8.2.1");
        Assert.assertTrue(citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTestNoVersion() throws XenAPIException, XmlRpcException {
        Mockito.when(hostMock.getSoftwareVersion(connectionMock)).thenReturn(new HashMap<>());
        Assert.assertFalse(citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
    }

    @Test
    public void isManagementNetworkOnVlanSupportedTestXenApiFailure() throws XenAPIException, XmlRpcException {
        Mockito.when(hostMock.getSoftwareVersion(connectionMock)).thenThrow(new XmlRpcException("unreachable"));
        Assert.assertFalse(citrixResourceBase.isManagementNetworkOnVlanSupported(connectionMock, hostMock));
    }

    private PIF.Record pifRecordWithVlan(Long vlan) {
        PIF.Record rec = new PIF.Record();
        rec.uuid = "pifUuid";
        rec.VLAN = vlan;
        return rec;
    }

    @Test
    public void isVlanAllowedForManagementPifTestUntagged() throws XenAPIException, XmlRpcException {
        Assert.assertTrue(citrixResourceBase.isVlanAllowedForManagementPif(connectionMock, hostMock, pifRecordWithVlan(null)));
        Assert.assertTrue(citrixResourceBase.isVlanAllowedForManagementPif(connectionMock, hostMock, pifRecordWithVlan(-1L)));
        Mockito.verify(hostMock, Mockito.never()).getSoftwareVersion(connectionMock);
    }

    @Test
    public void isVlanAllowedForManagementPifTestTagged() throws XenAPIException, XmlRpcException {
        mockProductVersion("7.1.2");
        Assert.assertFalse(citrixResourceBase.isVlanAllowedForManagementPif(connectionMock, hostMock, pifRecordWithVlan(100L)));
        mockProductVersion("8.2.1");
        Assert.assertTrue(citrixResourceBase.isVlanAllowedForManagementPif(connectionMock, hostMock, pifRecordWithVlan(100L)));
    }

    private PIF.Record mockManagementPifOnVlan(long vlan) throws XenAPIException, XmlRpcException {
        PIF pif = Mockito.mock(PIF.class);
        PIF.Record rec = pifRecordWithVlan(vlan);
        rec.management = true;
        rec.network = Mockito.mock(Network.class);
        Mockito.when(pif.getRecord(connectionMock)).thenReturn(rec);
        Mockito.when(hostMock.getPIFs(connectionMock)).thenReturn(Set.of(pif));
        return rec;
    }

    @Test
    public void getManagementNetworkTestVlanOnProductVersion8() throws XenAPIException, XmlRpcException {
        mockProductVersion("8.2.1");
        PIF.Record pifRecord = mockManagementPifOnVlan(100L);
        Network.Record networkRecord = new Network.Record();
        Mockito.when(pifRecord.network.getRecord(connectionMock)).thenReturn(networkRecord);

        XsLocalNetwork network = citrixResourceBase.getManagementNetwork(connectionMock);

        Assert.assertSame(networkRecord, network.getNetworkRecord(connectionMock));
        Assert.assertSame(pifRecord, network.getPifRecord(connectionMock));
    }

    @Test(expected = CloudRuntimeException.class)
    public void getManagementNetworkTestVlanBeforeProductVersion8() throws XenAPIException, XmlRpcException {
        mockProductVersion("7.1.2");
        mockManagementPifOnVlan(100L);

        citrixResourceBase.getManagementNetwork(connectionMock);
    }
    @Test
    public void testUnknownRequestSequenceIsNotCancellable() {
        Assert.assertNotNull(citrixResourceBase.checkRequestSequenceIsNotCancellable(4242L));
        assertFalse(citrixResourceBase.cancelRequestSequence(4242L));
    }

    @Test
    public void destroyVdisLeftByRemovesOnlyWhatAppearedWithTheMovedVdisName() throws Exception {
        final Connection conn = Mockito.mock(Connection.class);
        final SR sr = Mockito.mock(SR.class);
        final VDI existing = Mockito.mock(VDI.class);
        final VDI leftover = Mockito.mock(VDI.class);
        final VDI someoneElses = Mockito.mock(VDI.class);
        Mockito.when(sr.getVDIs(conn)).thenReturn(new HashSet<>(Arrays.asList(existing, leftover, someoneElses)));
        Mockito.when(leftover.getNameLabel(conn)).thenReturn("DATA-7");
        Mockito.when(someoneElses.getNameLabel(conn)).thenReturn("ROOT-9");

        citrixResourceBase.destroyVdisLeftBy(conn, sr, new HashSet<>(Collections.singletonList(existing)), "DATA-7");

        Mockito.verify(leftover).destroy(conn);
        Mockito.verify(existing, Mockito.never()).destroy(conn);
        Mockito.verify(someoneElses, Mockito.never()).destroy(conn);
    }

    @Test
    public void destroyVdisLeftByOnADedicatedSrRemovesEverythingNew() throws Exception {
        final Connection conn = Mockito.mock(Connection.class);
        final SR sr = Mockito.mock(SR.class);
        final VDI previousBackup = Mockito.mock(VDI.class);
        final VDI partialCopy = Mockito.mock(VDI.class);
        Mockito.when(sr.getVDIs(conn)).thenReturn(new HashSet<>(Arrays.asList(previousBackup, partialCopy)));

        citrixResourceBase.destroyVdisLeftBy(conn, sr, new HashSet<>(Collections.singletonList(previousBackup)), null);

        Mockito.verify(partialCopy).destroy(conn);
        Mockito.verify(previousBackup, Mockito.never()).destroy(conn);
    }

    @Test
    public void destroyVdisLeftByDoesNothingWithoutABeforeSnapshot() throws Exception {
        final Connection conn = Mockito.mock(Connection.class);
        final SR sr = Mockito.mock(SR.class);

        citrixResourceBase.destroyVdisLeftBy(conn, sr, null, null);
        citrixResourceBase.destroyVdisLeftBy(conn, null, new HashSet<>(), null);

        Mockito.verify(sr, Mockito.never()).getVDIs(Mockito.any());
        Assert.assertNull(citrixResourceBase.vdisOn(conn, null));
    }
}
