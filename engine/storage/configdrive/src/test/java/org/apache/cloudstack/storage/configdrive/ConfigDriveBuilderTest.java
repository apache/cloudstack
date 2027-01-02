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

package org.apache.cloudstack.storage.configdrive;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.vm.NicProfile;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

@RunWith(MockitoJUnitRunner.class)
public class ConfigDriveBuilderTest {

    private static Map<Long, List<Network.Service>> supportedServices;

    @BeforeClass
    public static void beforeClass() throws Exception {
        supportedServices = Map.of(1L, List.of(Network.Service.UserData, Network.Service.Dhcp, Network.Service.Dns));
    }

    @Test
    public void writeFileTest() {
        try (MockedStatic<FileUtils> fileUtilsMocked = Mockito.mockStatic(FileUtils.class)) {

            ConfigDriveBuilder.writeFile(new File("folder"), "subfolder", "content");

            fileUtilsMocked.verify(() -> FileUtils.write(Mockito.any(File.class), Mockito.anyString(), Mockito.any(Charset.class), Mockito.eq(false)));
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void writeFileTestwriteFileTestIOExceptionWhileWritingFile() {
        try (MockedStatic<FileUtils> fileUtilsMocked = Mockito.mockStatic(FileUtils.class)) {
            fileUtilsMocked.when(() -> FileUtils.write(Mockito.any(File.class), Mockito.any(CharSequence.class), Mockito.any(Charset.class), Mockito.anyBoolean())).thenThrow(IOException.class);
            ConfigDriveBuilder.writeFile(new File("folder"), "subfolder", "content");
        }
    }

    @Test
    public void fileToBase64StringTest() throws Exception {
        try (MockedStatic<FileUtils> ignored = Mockito.mockStatic(FileUtils.class)) {

            String fileContent = "content";
            Mockito.when(FileUtils.readFileToByteArray(Mockito.any(File.class))).thenReturn(fileContent.getBytes());

            String returnedContentInBase64 = ConfigDriveBuilder.fileToBase64String(new File("file"));

            Assert.assertEquals("Y29udGVudA==", returnedContentInBase64);
        }
    }

    @Test(expected = IOException.class)
    public void fileToBase64StringTestIOException() throws Exception {
        try (MockedStatic<FileUtils> ignored = Mockito.mockStatic(FileUtils.class)) {

            Mockito.when(FileUtils.readFileToByteArray(Mockito.any(File.class))).thenThrow(IOException.class);

            ConfigDriveBuilder.fileToBase64String(new File("file"));
        }
    }

    @Test
    public void base64StringToFileTest() throws Exception {
        String encodedIsoData = "Y29udGVudA==";

        String parentFolder = "parentFolder";
        String fileName = "fileName";

        File parentFolderFile = new File(parentFolder);
        parentFolderFile.mkdir();

        ConfigDriveBuilder.base64StringToFile(encodedIsoData, parentFolder, fileName);

        File file = new File(parentFolderFile, fileName);
        String contentOfFile = new String(FileUtils.readFileToByteArray(file), StandardCharsets.US_ASCII);

        Assert.assertEquals("content", contentOfFile);

        file.delete();
        parentFolderFile.delete();
    }

    @Test(expected = CloudRuntimeException.class)
    public void buildConfigDriveTestNoVmDataAndNic() {
        ConfigDriveBuilder.buildConfigDrive(null, null, "teste", "C:", null, null);
    }

    @Test(expected = CloudRuntimeException.class)
    public void buildConfigDriveTestIoException() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.writeVendorDataJsonFile(nullable(File.class))).thenThrow(CloudRuntimeException.class);
            Mockito.when(ConfigDriveBuilder.buildConfigDrive(null, new ArrayList<>(), "teste", "C:", null, supportedServices)).thenCallRealMethod();
            ConfigDriveBuilder.buildConfigDrive(null, new ArrayList<>(), "teste", "C:", null, supportedServices);
        }
    }

    @Test
    public void buildConfigDriveTest() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.writeVendorDataJsonFile(Mockito.any(File.class))).then(invocationOnMock -> null);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.writeVmMetadata(Mockito.anyList(), Mockito.anyString(), Mockito.any(File.class), anyMap())).then(invocationOnMock -> null);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.linkUserData((Mockito.anyString()))).then(invocationOnMock -> null);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso(Mockito.anyString(), Mockito.anyString(), Mockito.anyString())).thenAnswer(invocation -> "mockIsoDataBase64");

            NicProfile mockedNicProfile = Mockito.mock(NicProfile.class);
            Mockito.when(mockedNicProfile.getId()).thenReturn(1L);

            //force execution of real method
            Mockito.when(ConfigDriveBuilder.buildConfigDrive(List.of(mockedNicProfile), new ArrayList<>(), "teste", "C:", null, supportedServices)).thenCallRealMethod();

            String returnedIsoData = ConfigDriveBuilder.buildConfigDrive(List.of(mockedNicProfile), new ArrayList<>(), "teste", "C:", null, supportedServices);

            Assert.assertEquals("mockIsoDataBase64", returnedIsoData);

            configDriveBuilderMocked.verify(() -> {
                ConfigDriveBuilder.writeVendorDataJsonFile(Mockito.any(File.class));
                ConfigDriveBuilder.writeVmMetadata(Mockito.anyList(), Mockito.anyString(), Mockito.any(File.class), anyMap());
                ConfigDriveBuilder.linkUserData(Mockito.anyString());
                ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso(Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
            });
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void writeVendorDataJsonFileTestCannotCreateOpenStackFolder() {
        File folderFileMock = Mockito.mock(File.class);
        Mockito.doReturn(false).when(folderFileMock).mkdirs();

        ConfigDriveBuilder.writeVendorDataJsonFile(folderFileMock);
    }

    @Test(expected = CloudRuntimeException.class)
    public void writeVendorDataJsonFileTest() {
        File folderFileMock = Mockito.mock(File.class);
        Mockito.doReturn(false).when(folderFileMock).mkdirs();

        ConfigDriveBuilder.writeVendorDataJsonFile(folderFileMock);
    }

    @Test
    public void writeVendorDataJsonFileTestCreatingFolder() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            File folderFileMock = Mockito.mock(File.class);
            Mockito.doReturn(false).when(folderFileMock).exists();
            Mockito.doReturn(true).when(folderFileMock).mkdirs();

            //force execution of real method
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.writeVendorDataJsonFile(folderFileMock)).thenCallRealMethod();

            ConfigDriveBuilder.writeVendorDataJsonFile(folderFileMock);

            Mockito.verify(folderFileMock).exists();
            Mockito.verify(folderFileMock).mkdirs();

            configDriveBuilderMocked.verify(() -> {
                ConfigDriveBuilder.writeFile(Mockito.any(File.class), Mockito.eq("vendor_data.json"), Mockito.eq("{}"));
                ConfigDriveBuilder.writeFile(Mockito.any(File.class), Mockito.eq("network_data.json"), Mockito.eq("{}"));
            });
        }
    }

    @Test
    public void writeVmMetadataTest() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            Mockito.when(ConfigDriveBuilder.createJsonObjectWithVmData(Mockito.anyList(), Mockito.anyString(), Mockito.anyMap())).thenReturn(new JsonObject());

            List<String[]> vmData = new ArrayList<>();
            vmData.add(new String[]{"dataType", "fileName", "content"});
            vmData.add(new String[]{"dataType2", "fileName2", "content2"});

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.writeVmMetadata(vmData, "metadataFile", new File("folder"), new HashMap<>())).thenCallRealMethod();

            ConfigDriveBuilder.writeVmMetadata(vmData, "metadataFile", new File("folder"), new HashMap<>());

            configDriveBuilderMocked.verify(() -> {
                ConfigDriveBuilder.createJsonObjectWithVmData(vmData, "metadataFile", new HashMap<>());
                ConfigDriveBuilder.writeFile(Mockito.any(File.class), Mockito.eq("meta_data.json"), Mockito.eq("{}"));
            });
        }
    }

    @Test
    public void linkUserDataTestUserDataFilePathDoesNotExist() {
        File fileMock = Mockito.mock(File.class);
        Mockito.doReturn(false).when(fileMock).exists();

        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
             MockedConstruction<Script> scriptMock = Mockito.mockConstruction(Script.class)
        ) {
            Mockito.when(ConfigDriveBuilder.getFile(anyString())).thenReturn(fileMock);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.linkUserData(anyString())).thenCallRealMethod();
            ConfigDriveBuilder.linkUserData("test");
            scriptMock.constructed().forEach(s -> Mockito.verify(s, times(0)).execute());
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void linkUserDataTestUserDataFilePathExistAndExecutionPresentedSomeError() {
        File fileMock = Mockito.mock(File.class);
        Mockito.doReturn(true).when(fileMock).exists();

        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
             MockedConstruction<Script> ignored = Mockito.mockConstruction(Script.class, (mock, context) -> {
                 Mockito.doReturn("message").when(mock).execute();
             })
        ) {
            Mockito.when(ConfigDriveBuilder.getFile(anyString())).thenReturn(fileMock);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.linkUserData(anyString())).thenCallRealMethod();
            ConfigDriveBuilder.linkUserData("test");
        }
    }

    @Test
    public void linkUserDataTest() {
        String tempDirName = "test";

        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
             MockedConstruction<Script> scriptMock = Mockito.mockConstruction(Script.class, (mock, context) -> {
                 Mockito.doReturn(StringUtils.EMPTY).when(mock).execute();
             })
        ) {
            File fileMock = Mockito.mock(File.class);
            Mockito.doReturn(true).when(fileMock).exists();
            Mockito.when(ConfigDriveBuilder.getFile(anyString())).thenReturn(fileMock);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.linkUserData(anyString())).thenCallRealMethod();

            ConfigDriveBuilder.linkUserData(tempDirName);
            Script mockedScript = scriptMock.constructed().get(0);
            Mockito.verify(mockedScript).add(tempDirName + ConfigDrive.cloudStackConfigDriveName + "userdata/user_data.txt");
            Mockito.verify(mockedScript).add(tempDirName + ConfigDrive.openStackConfigDriveName + "user_data");
            Mockito.verify(mockedScript).execute();
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void generateAndRetrieveIsoAsBase64IsoTestGenIsoFailure() throws Exception {

        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
        MockedConstruction<Script> ignored = Mockito.mockConstruction(Script.class, (mock, context) -> {
            Mockito.doReturn("scriptMessage").when(mock).execute();
        })) {
            configDriveBuilderMocked.when(ConfigDriveBuilder::getProgramToGenerateIso).thenReturn("/usr/bin/genisoimage");

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso(anyString(), anyString(), anyString())).thenCallRealMethod();
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString())).thenCallRealMethod();
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString(), anyString())).thenCallRealMethod();

            ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso("isoFileName", "driveLabel", "tempDirName");
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void generateAndRetrieveIsoAsBase64IsoTestIsoTooBig() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
             MockedConstruction<Script> ignored = Mockito.mockConstruction(Script.class, (mock, context) -> {
                 Mockito.doReturn(StringUtils.EMPTY).when(mock).execute();
             })) {
            File fileMock = Mockito.mock(File.class);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString())).thenReturn(fileMock);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString(), anyString())).thenReturn(fileMock);

            Mockito.when(fileMock.getAbsolutePath()).thenReturn("");
            Mockito.when(fileMock.length()).thenReturn(64L * 1024L * 1024L + 1L);
            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenReturn("/usr/bin/genisoimage");

            Mockito.when(ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso(nullable(String.class), nullable(String.class), nullable(String.class))).thenCallRealMethod();

            ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso("isoFileName", "driveLabel", "tempDirName");
        }
    }

    @Test
    public void generateAndRetrieveIsoAsBase64IsoTest() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class);
             MockedConstruction<Script> scriptMockedConstruction = Mockito.mockConstruction(Script.class, (mock, context) -> {
                 Mockito.doReturn(StringUtils.EMPTY).when(mock).execute();
             })) {

            File fileMock = Mockito.mock(File.class);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString(), anyString())).thenReturn(fileMock);
            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.getFile(anyString())).thenReturn(fileMock);

            Mockito.when(fileMock.getAbsolutePath()).thenReturn("absolutePath");
            Mockito.doReturn(64L * 1024L * 1024L).when(fileMock).length();

            Mockito.when(ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso(nullable(String.class), nullable(String.class), nullable(String.class))).thenCallRealMethod();

            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenReturn("/usr/bin/genisoimage");

            ConfigDriveBuilder.generateAndRetrieveIsoAsBase64Iso("isoFileName", "driveLabel", "tempDirName");

            Script scriptMock = scriptMockedConstruction.constructed().get(0);
            InOrder inOrder = Mockito.inOrder(scriptMock);
            inOrder.verify(scriptMock).add("-o", "absolutePath");
            inOrder.verify(scriptMock).add("-ldots");
            inOrder.verify(scriptMock).add("-allow-lowercase");
            inOrder.verify(scriptMock).add("-allow-multidot");
            inOrder.verify(scriptMock).add("-cache-inodes");
            inOrder.verify(scriptMock).add("-l");
            inOrder.verify(scriptMock).add("-quiet");
            inOrder.verify(scriptMock).add("-J");
            inOrder.verify(scriptMock).add("-r");
            inOrder.verify(scriptMock).add("-V", "driveLabel");
            inOrder.verify(scriptMock).add("tempDirName");
            inOrder.verify(scriptMock).execute();


            configDriveBuilderMocked.verify(() -> ConfigDriveBuilder.fileToBase64String(nullable(File.class)));
        }
    }

    @Test
    public void createJsonObjectWithVmDataTesT() {

        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            Mockito.when(ConfigDriveBuilder.createJsonObjectWithVmData(Mockito.anyList(), Mockito.anyString(), Mockito.nullable(Map.class))).thenCallRealMethod();

            List<String[]> vmData = new ArrayList<>();
            vmData.add(new String[]{"dataType", "fileName", "content"});
            vmData.add(new String[]{"dataType2", "fileName2", "content2"});

            ConfigDriveBuilder.createJsonObjectWithVmData(vmData, "tempDirName", new HashMap<>());

            configDriveBuilderMocked.verify(() -> {
                ConfigDriveBuilder.createFileInTempDirAnAppendOpenStackMetadataToJsonObject(Mockito.eq("tempDirName"), Mockito.any(JsonObject.class), Mockito.eq("dataType"), Mockito.eq("fileName"),
                        Mockito.eq("content"), Mockito.anyMap());
                ConfigDriveBuilder.createFileInTempDirAnAppendOpenStackMetadataToJsonObject(Mockito.eq("tempDirName"), Mockito.any(JsonObject.class), Mockito.eq("dataType2"), Mockito.eq("fileName2"),
                        Mockito.eq("content2"), Mockito.anyMap());
            });
        }
    }

    private static final String KEY_ONE = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFeMnwadvS7Z/sN0yCVnfcMgvxrmlNr2zElAMlFvbsP2";
    private static final String KEY_TWO = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIEPnHzS1LN+3VoXrUBWhRlIbWlSiqVdPynRNDy4bnLOn";

    private JsonObject buildOpenStackKeys(String content) {
        JsonObject metadata = new JsonObject();
        ConfigDriveBuilder.buildOpenStackMetaData(metadata, NetworkModel.METATDATA_DIR, NetworkModel.PUBLIC_KEYS_FILE, content);
        return metadata;
    }

    private void assertOpenStackKey(JsonObject metadata, int index, String name, String data) {
        JsonObject key = metadata.getAsJsonArray("keys").get(index).getAsJsonObject();
        Assert.assertEquals("ssh", key.get("type").getAsString());
        Assert.assertEquals(name, key.get("name").getAsString());
        Assert.assertEquals(data, key.get("data").getAsString());
        Assert.assertEquals(data, metadata.getAsJsonObject("public_keys").get(name).getAsString());
    }

    @Test
    public void buildOpenStackMetaDataTestSingleKey() {
        JsonObject metadata = buildOpenStackKeys(KEY_ONE);

        Assert.assertEquals(1, metadata.getAsJsonArray("keys").size());
        Assert.assertEquals(1, metadata.getAsJsonObject("public_keys").size());
        assertOpenStackKey(metadata, 0, "key", KEY_ONE);
    }

    @Test
    public void buildOpenStackMetaDataTestSingleKeyNamedAfterComment() {
        JsonObject metadata = buildOpenStackKeys(KEY_ONE + " user@laptop\n");

        Assert.assertEquals(1, metadata.getAsJsonArray("keys").size());
        assertOpenStackKey(metadata, 0, "user@laptop", KEY_ONE + " user@laptop");
    }

    @Test
    public void buildOpenStackMetaDataTestMultipleKeysBecomeSeparateEntries() {
        JsonObject metadata = buildOpenStackKeys(KEY_ONE + "\n" + KEY_TWO + " user@laptop");

        Assert.assertEquals(2, metadata.getAsJsonArray("keys").size());
        Assert.assertEquals(2, metadata.getAsJsonObject("public_keys").size());
        assertOpenStackKey(metadata, 0, "key0", KEY_ONE);
        assertOpenStackKey(metadata, 1, "user@laptop", KEY_TWO + " user@laptop");
        for (Map.Entry<String, JsonElement> entry : metadata.getAsJsonObject("public_keys").entrySet()) {
            Assert.assertFalse(entry.getValue().getAsString().contains("\n"));
        }
    }

    @Test
    public void buildOpenStackMetaDataTestDuplicateCommentsAndBlankLines() {
        JsonObject metadata = buildOpenStackKeys("\r\n" + KEY_ONE + " shared\n\n" + KEY_TWO + " shared\n");

        Assert.assertEquals(2, metadata.getAsJsonArray("keys").size());
        assertOpenStackKey(metadata, 0, "shared", KEY_ONE + " shared");
        assertOpenStackKey(metadata, 1, "key1", KEY_TWO + " shared");
    }

    @Test
    public void buildOpenStackMetaDataTestUnnamedKeyDoesNotOverwriteCommentName() {
        JsonObject metadata = buildOpenStackKeys(KEY_ONE + " key1\n" + KEY_TWO);

        Assert.assertEquals(2, metadata.getAsJsonArray("keys").size());
        Assert.assertEquals(2, metadata.getAsJsonObject("public_keys").size());
        assertOpenStackKey(metadata, 0, "key1", KEY_ONE + " key1");
        assertOpenStackKey(metadata, 1, "key2", KEY_TWO);
    }

    @Test
    public void buildOpenStackMetaDataTestDuplicateCommentSkipsOccupiedFallbackNames() {
        JsonObject metadata = buildOpenStackKeys(KEY_ONE + " key2\n" + KEY_TWO + " key3\n" + KEY_ONE + " key2");

        Assert.assertEquals(3, metadata.getAsJsonArray("keys").size());
        Assert.assertEquals(3, metadata.getAsJsonObject("public_keys").size());
        assertOpenStackKey(metadata, 0, "key2", KEY_ONE + " key2");
        assertOpenStackKey(metadata, 1, "key3", KEY_TWO + " key3");
        assertOpenStackKey(metadata, 2, "key4", KEY_ONE + " key2");
    }

    @Test
    public void buildOpenStackMetaDataTestOtherFilesAndDataTypesUntouched() {
        JsonObject metadata = new JsonObject();
        ConfigDriveBuilder.buildOpenStackMetaData(metadata, NetworkModel.METATDATA_DIR, NetworkModel.PUBLIC_KEYS_FILE, "");
        ConfigDriveBuilder.buildOpenStackMetaData(metadata, NetworkModel.USERDATA_DIR, NetworkModel.PUBLIC_KEYS_FILE, KEY_ONE);
        Assert.assertEquals(0, metadata.size());

        ConfigDriveBuilder.buildOpenStackMetaData(metadata, NetworkModel.METATDATA_DIR, NetworkModel.LOCAL_HOSTNAME_FILE, "vm-1");
        Assert.assertEquals("vm-1", metadata.get(NetworkModel.openStackFileMapping.get(NetworkModel.LOCAL_HOSTNAME_FILE)).getAsString());
    }

    @Test
    public void buildCustomUserdataParamsMetadataTestNullContent() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {
            JsonObject metadata = new JsonObject();
            String dataType = "dataType1";
            String fileName = "testFileName";
            String content = null;
            Map<String, String> customUserdataParams = new HashMap<>();
            customUserdataParams.put(fileName, content);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.buildCustomUserdataParamsMetaData(metadata, dataType, fileName, content, customUserdataParams)).thenCallRealMethod();

            ConfigDriveBuilder.buildCustomUserdataParamsMetaData(metadata, dataType, fileName, content, customUserdataParams);

            Assert.assertNull(metadata.getAsJsonPrimitive(fileName));
        }
    }

    @Test
    public void buildCustomUserdataParamsMetadataTestWithContent() {
        try (MockedStatic<ConfigDriveBuilder> configDriveBuilderMocked = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            JsonObject metadata = new JsonObject();
            String dataType = "metadata";
            String fileName = "testFileName";
            String content = "testContent";
            Map<String, String> customUserdataParams = new HashMap<>();
            customUserdataParams.put(fileName, content);

            configDriveBuilderMocked.when(() -> ConfigDriveBuilder.buildCustomUserdataParamsMetaData(metadata, dataType, fileName, content, customUserdataParams)).thenCallRealMethod();

            ConfigDriveBuilder.buildCustomUserdataParamsMetaData(metadata, dataType, fileName, content, customUserdataParams);

            Assert.assertEquals(content, metadata.getAsJsonPrimitive(fileName).getAsString());
        }
    }

    @Test
    public void getProgramToGenerateIsoTestGenIsoExistsAndIsExecutable() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            File genIsoFileMock = Mockito.mock(File.class);
            Mockito.doReturn(true).when(genIsoFileMock).exists();
            Mockito.doReturn(true).when(genIsoFileMock).canExecute();

            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/genisoimage")).thenReturn(genIsoFileMock);
            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenCallRealMethod();

            ConfigDriveBuilder.getProgramToGenerateIso();

            Mockito.verify(genIsoFileMock, Mockito.times(2)).exists();
            Mockito.verify(genIsoFileMock).canExecute();
            Mockito.verify(genIsoFileMock).getAbsolutePath();
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void getProgramToGenerateIsoTestGenIsoExistsbutNotExecutable() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            File genIsoFileMock = Mockito.mock(File.class);
            Mockito.doReturn(true).when(genIsoFileMock).exists();
            Mockito.doReturn(false).when(genIsoFileMock).canExecute();

            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/genisoimage")).thenReturn(genIsoFileMock);

            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenCallRealMethod();

            ConfigDriveBuilder.getProgramToGenerateIso();
        }
    }

    @Test
    public void getProgramToGenerateIsoTestNotGenIsoMkIsoInLinux() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {

            File genIsoFileMock = Mockito.mock(File.class);
            Mockito.doReturn(false).when(genIsoFileMock).exists();

            File mkIsoProgramInLinuxFileMock = Mockito.mock(File.class);
            Mockito.doReturn(true).when(mkIsoProgramInLinuxFileMock).exists();
            Mockito.doReturn(true).when(mkIsoProgramInLinuxFileMock).canExecute();

            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/genisoimage")).thenReturn(genIsoFileMock);
            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/mkisofs")).thenReturn(mkIsoProgramInLinuxFileMock);

            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenCallRealMethod();

            ConfigDriveBuilder.getProgramToGenerateIso();

            Mockito.verify(genIsoFileMock, Mockito.times(1)).exists();
            Mockito.verify(genIsoFileMock, Mockito.times(0)).canExecute();
            Mockito.verify(genIsoFileMock, Mockito.times(0)).getAbsolutePath();

            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(2)).exists();
            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(1)).canExecute();
            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(1)).getAbsolutePath();
        }
    }

    @Test
    public void getProgramToGenerateIsoTestMkIsoMac() throws Exception {
        try (MockedStatic<ConfigDriveBuilder> ignored = Mockito.mockStatic(ConfigDriveBuilder.class)) {


            File genIsoFileMock = Mockito.mock(File.class);
            Mockito.doReturn(false).when(genIsoFileMock).exists();

            File mkIsoProgramInLinuxFileMock = Mockito.mock(File.class);
            Mockito.doReturn(false).when(mkIsoProgramInLinuxFileMock).exists();

            File mkIsoProgramInMacOsFileMock = Mockito.mock(File.class);
            Mockito.doReturn(true).when(mkIsoProgramInMacOsFileMock).exists();
            Mockito.doReturn(true).when(mkIsoProgramInMacOsFileMock).canExecute();

            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/genisoimage")).thenReturn(genIsoFileMock);
            Mockito.when(ConfigDriveBuilder.getFile("/usr/bin/mkisofs")).thenReturn(mkIsoProgramInLinuxFileMock);
            Mockito.when(ConfigDriveBuilder.getFile("/usr/local/bin/mkisofs")).thenReturn(mkIsoProgramInMacOsFileMock);

            Mockito.when(ConfigDriveBuilder.getProgramToGenerateIso()).thenCallRealMethod();


            ConfigDriveBuilder.getProgramToGenerateIso();

            Mockito.verify(genIsoFileMock, Mockito.times(1)).exists();
            Mockito.verify(genIsoFileMock, Mockito.times(0)).canExecute();
            Mockito.verify(genIsoFileMock, Mockito.times(0)).getAbsolutePath();

            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(1)).exists();
            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(0)).canExecute();
            Mockito.verify(mkIsoProgramInLinuxFileMock, Mockito.times(0)).getAbsolutePath();

            Mockito.verify(mkIsoProgramInMacOsFileMock, Mockito.times(1)).exists();
            Mockito.verify(mkIsoProgramInMacOsFileMock, Mockito.times(1)).canExecute();
            Mockito.verify(mkIsoProgramInMacOsFileMock, Mockito.times(1)).getAbsolutePath();
        }
    }

    @Test
    public void testWriteNetworkData() throws Exception {
        // Setup
        NicProfile nicp = mock(NicProfile.class);
        Mockito.when(nicp.getId()).thenReturn(1L);

        Mockito.when(nicp.getMacAddress()).thenReturn("00:00:00:00:00:00");
        Mockito.when(nicp.getMtu()).thenReturn(2000);

        Mockito.when(nicp.getIPv4Address()).thenReturn("172.31.0.10");
        Mockito.when(nicp.getDeviceId()).thenReturn(1);
        Mockito.when(nicp.getIPv4Netmask()).thenReturn("255.255.255.0");
        Mockito.when(nicp.getUuid()).thenReturn("NETWORK UUID");
        Mockito.when(nicp.getIPv4Gateway()).thenReturn("172.31.0.1");


        Mockito.when(nicp.getIPv6Address()).thenReturn("2001:db8:0:1234:0:567:8:1");
        Mockito.when(nicp.getIPv6Cidr()).thenReturn("2001:db8:0:1234:0:567:8:1/64");
        Mockito.when(nicp.getIPv6Gateway()).thenReturn("2001:db8:0:1234:0:567:8::1");

        Mockito.when(nicp.getIPv4Dns1()).thenReturn("8.8.8.8");
        Mockito.when(nicp.getIPv4Dns2()).thenReturn("1.1.1.1");
        Mockito.when(nicp.getIPv6Dns1()).thenReturn("2001:4860:4860::8888");
        Mockito.when(nicp.getIPv6Dns2()).thenReturn("2001:4860:4860::8844");


        List<Network.Service> services1 = Arrays.asList(Network.Service.Dhcp, Network.Service.Dns);

        Map<Long, List<Network.Service>> supportedServices = new HashMap<>();
        supportedServices.put(1L, services1);

        TemporaryFolder folder = new TemporaryFolder();
        folder.create();
        File openStackFolder = folder.newFolder("openStack");

        // Expected JSON structure
        String expectedJson = "{" +
                "  \"links\": [" +
                "    {" +
                "      \"ethernet_mac_address\": \"00:00:00:00:00:00\"," +
                "      \"id\": \"eth1\"," +
                "      \"mtu\": 2000," +
                "      \"type\": \"phy\"" +
                "    }" +
                "  ]," +
                "  \"networks\": [" +
                "    {" +
                "      \"id\": \"eth1\"," +
                "      \"ip_address\": \"172.31.0.10\"," +
                "      \"link\": \"eth1\"," +
                "      \"netmask\": \"255.255.255.0\"," +
                "      \"network_id\": \"NETWORK UUID\"," +
                "      \"type\": \"ipv4\"," +
                "      \"routes\": [" +
                "        {" +
                "          \"gateway\": \"172.31.0.1\"," +
                "          \"netmask\": \"0.0.0.0\"," +
                "          \"network\": \"0.0.0.0\"" +
                "        }" +
                "      ]" +
                "    }," +
                "    {" +
                "      \"id\": \"eth1\"," +
                "      \"ip_address\": \"2001:db8:0:1234:0:567:8:1\"," +
                "      \"link\": \"eth1\"," +
                "      \"netmask\": \"64\"," +
                "      \"network_id\": \"NETWORK UUID\"," +
                "      \"type\": \"ipv6\"," +
                "      \"routes\": [" +
                "        {" +
                "          \"gateway\": \"2001:db8:0:1234:0:567:8::1\"," +
                "          \"netmask\": \"0\"," +
                "          \"network\": \"::\"" +
                "        }" +
                "      ]" +
                "    }" +
                "  ]," +
                "  \"services\": [" +
                "    {" +
                "      \"address\": \"8.8.8.8\"," +
                "      \"type\": \"dns\"" +
                "    }," +
                "    {" +
                "      \"address\": \"1.1.1.1\"," +
                "      \"type\": \"dns\"" +
                "    }," +
                "    {" +
                "      \"address\": \"2001:4860:4860::8888\"," +
                "      \"type\": \"dns\"" +
                "    }," +
                "    {" +
                "      \"address\": \"2001:4860:4860::8844\"," +
                "      \"type\": \"dns\"" +
                "    }" +
                "  ]" +
                "}";

        // Action
        ConfigDriveBuilder.writeNetworkData(Arrays.asList(nicp), supportedServices, openStackFolder);

        // Verify
        File networkDataFile = new File(openStackFolder, "network_data.json");
        String content = FileUtils.readFileToString(networkDataFile, StandardCharsets.UTF_8);
        JsonObject actualJson = new JsonParser().parse(content).getAsJsonObject();
        JsonObject expectedJsonObject = new JsonParser().parse(expectedJson).getAsJsonObject();

        Assert.assertEquals(expectedJsonObject, actualJson);
        folder.delete();
    }

    @Test
    public void testWriteNetworkDataEmptyJson() throws Exception {
        // Setup
        NicProfile nicp = mock(NicProfile.class);
        List<Network.Service> services1 = Collections.emptyList();

        Map<Long, List<Network.Service>> supportedServices = new HashMap<>();
        supportedServices.put(1L, services1);

        TemporaryFolder folder = new TemporaryFolder();
        folder.create();
        File openStackFolder = folder.newFolder("openStack");

        // Expected JSON structure
        String expectedJson = "{}";

        // Action
        ConfigDriveBuilder.writeNetworkData(Arrays.asList(nicp), supportedServices, openStackFolder);

        // Verify
        File networkDataFile = new File(openStackFolder, "network_data.json");
        String content = FileUtils.readFileToString(networkDataFile, StandardCharsets.UTF_8);
        JsonObject actualJson = new JsonParser().parse(content).getAsJsonObject();
        JsonObject expectedJsonObject = new JsonParser().parse(expectedJson).getAsJsonObject();

        Assert.assertEquals(expectedJsonObject, actualJson);
        folder.delete();
    }

    private NicProfile directRoutedNicProfile() {
        NicProfile nic = new NicProfile();
        nic.setId(1L);
        nic.setDeviceId(0);
        nic.setMacAddress("02:00:4c:5f:00:01");
        nic.setIPv4Address("203.0.113.55");
        nic.setIPv4Netmask("255.255.255.255");
        nic.setIPv4Gateway("169.254.0.1");
        nic.setIPv6Address("2001:db8:1::55");
        nic.setIPv6Cidr("2001:db8:1::55/128");
        nic.setIPv6Gateway("fe80::1");
        nic.setIPv4Dns1("8.8.8.8");
        return nic;
    }

    private NicProfile sharedNicProfile() {
        NicProfile nic = new NicProfile();
        nic.setId(1L);
        nic.setDeviceId(0);
        nic.setMacAddress("02:00:4c:5f:00:02");
        nic.setIPv4Address("10.1.1.55");
        nic.setIPv4Netmask("255.255.255.0");
        nic.setIPv4Gateway("10.1.1.1");
        return nic;
    }

    @Test
    public void isDirectRoutedNicRecognisesHostRouteForm() {
        Assert.assertTrue(ConfigDriveBuilder.isDirectRoutedNic(directRoutedNicProfile()));
    }

    @Test
    public void isDirectRoutedNicRecognisesIpv6OnlyForm() {
        NicProfile nic = directRoutedNicProfile();
        nic.setIPv4Address(null);
        nic.setIPv4Netmask(null);
        nic.setIPv4Gateway(null);
        Assert.assertTrue(ConfigDriveBuilder.isDirectRoutedNic(nic));
    }

    @Test
    public void isDirectRoutedNicRejectsOrdinaryNics() {
        Assert.assertFalse(ConfigDriveBuilder.isDirectRoutedNic(sharedNicProfile()));
        Assert.assertFalse(ConfigDriveBuilder.isDirectRoutedNic(null));
        NicProfile hostMaskOnly = sharedNicProfile();
        hostMaskOnly.setIPv4Netmask("255.255.255.255");
        Assert.assertFalse(ConfigDriveBuilder.isDirectRoutedNic(hostMaskOnly));
    }

    @Test
    public void ordinaryNicRouteGenerationIsUnchanged() {
        JsonArray networks = ConfigDriveBuilder.getNetworksJsonArrayForNic(sharedNicProfile());
        JsonObject ipv4Network = networks.get(0).getAsJsonObject();
        JsonArray routes = ipv4Network.getAsJsonArray("routes");
        Assert.assertEquals(1, routes.size());
        JsonObject defaultRoute = routes.get(0).getAsJsonObject();
        Assert.assertEquals("0.0.0.0", defaultRoute.get("network").getAsString());
        Assert.assertEquals("0.0.0.0", defaultRoute.get("netmask").getAsString());
        Assert.assertEquals("10.1.1.1", defaultRoute.get("gateway").getAsString());
    }

    /**
     * A direct routed NIC's IPv4 default route needs the on-link flag, which cloud-init derives
     * only from a network-level "gateway" key (whitelisted by its OpenStack converter), never
     * from a routes-list entry. So the gateway key replaces the default route for these NICs;
     * the IPv6 route (link-local next hop, on-link by definition) keeps the routes form.
     */
    @Test
    public void directRoutedNicEmitsGatewayKeyInsteadOfDefaultRoute() {
        JsonArray networks = ConfigDriveBuilder.getNetworksJsonArrayForNic(directRoutedNicProfile());
        JsonObject ipv4Network = networks.get(0).getAsJsonObject();
        Assert.assertEquals("ipv4", ipv4Network.get("type").getAsString());
        Assert.assertEquals("169.254.0.1", ipv4Network.get("gateway").getAsString());
        Assert.assertFalse("no default route entry next to the gateway key, cloud-init would render it without on-link",
                ipv4Network.has("routes"));

        JsonObject ipv6Network = networks.get(1).getAsJsonObject();
        Assert.assertEquals("ipv6", ipv6Network.get("type").getAsString());
        Assert.assertFalse(ipv6Network.has("gateway"));
        JsonArray ipv6Routes = ipv6Network.getAsJsonArray("routes");
        Assert.assertEquals(1, ipv6Routes.size());
        Assert.assertEquals("fe80::1", ipv6Routes.get(0).getAsJsonObject().get("gateway").getAsString());
    }

    @Test
    public void networkDataIsGeneratedForDirectRoutedNicWithoutDhcpOrDns() throws Exception {
        TemporaryFolder folder = new TemporaryFolder();
        folder.create();
        try {
            Map<Long, List<Network.Service>> userDataOnly = Map.of(1L, List.of(Network.Service.UserData));
            ConfigDriveBuilder.writeNetworkData(List.of(directRoutedNicProfile()), userDataOnly, folder.getRoot());
            String json = FileUtils.readFileToString(new File(folder.getRoot(), "network_data.json"), com.cloud.utils.StringUtils.getPreferredCharset());
            Assert.assertTrue("direct routed nic must appear in network_data.json", json.contains("203.0.113.55"));
            Assert.assertTrue(json.contains("169.254.0.1"));
        } finally {
            folder.delete();
        }
    }

    @Test
    public void networkDataCoversEveryNicWhenOneIsDirectRouted() throws Exception {
        TemporaryFolder folder = new TemporaryFolder();
        folder.create();
        try {
            NicProfile shared = sharedNicProfile();
            shared.setId(2L);
            shared.setDeviceId(1);
            Map<Long, List<Network.Service>> userDataOnly = Map.of(1L, List.of(Network.Service.UserData), 2L, List.of(Network.Service.UserData));
            ConfigDriveBuilder.writeNetworkData(List.of(directRoutedNicProfile(), shared), userDataOnly, folder.getRoot());
            String json = FileUtils.readFileToString(new File(folder.getRoot(), "network_data.json"), com.cloud.utils.StringUtils.getPreferredCharset());
            Assert.assertTrue(json.contains("203.0.113.55"));
            Assert.assertTrue("the other nic must be written too, or cloud-init leaves it unconfigured", json.contains(shared.getIPv4Address()));
        } finally {
            folder.delete();
        }
    }

    @Test
    public void networkDataStaysEmptyForOrdinaryNicWithoutDhcpOrDns() throws Exception {
        TemporaryFolder folder = new TemporaryFolder();
        folder.create();
        try {
            Map<Long, List<Network.Service>> userDataOnly = Map.of(1L, List.of(Network.Service.UserData));
            ConfigDriveBuilder.writeNetworkData(List.of(sharedNicProfile()), userDataOnly, folder.getRoot());
            String json = FileUtils.readFileToString(new File(folder.getRoot(), "network_data.json"), com.cloud.utils.StringUtils.getPreferredCharset());
            Assert.assertEquals("historical gate must be preserved for ordinary nics", "{}", json);
        } finally {
            folder.delete();
        }
    }

}
