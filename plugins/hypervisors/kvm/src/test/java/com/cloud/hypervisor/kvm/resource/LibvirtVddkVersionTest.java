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

package com.cloud.hypervisor.kvm.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.agent.api.ReadyAnswer;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import com.cloud.host.Host;
import com.cloud.hypervisor.kvm.resource.wrapper.LibvirtReadyCommandWrapper;
import com.cloud.utils.script.Script;

public class LibvirtVddkVersionTest {
    private static final String PLUGIN = "name=vddk\nversion=2.0.0\n";
    private static final String LOADED = PLUGIN + "vddk_library_version=8\nvddk_dll=/opt/vddk/lib/libvixDiskLib.so.8.0.3\n";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final LibvirtComputingResource host = Mockito.spy(new LibvirtComputingResource());

    private String installation(String name) throws IOException {
        Path root = folder.newFolder(name).toPath();
        Files.createFile(Files.createDirectory(root.resolve("lib64")).resolve("libvixDiskLib.so.8"));
        return root.toString();
    }

    private final List<List<String>> commands = new ArrayList<>();

    private MockedConstruction<ProcessBuilder> plugin(String... outputs) {
        return Mockito.mockConstruction(ProcessBuilder.class, (command, context) -> {
            commands.add(Arrays.asList((String[]) context.arguments().get(0)));
            Process process = Mockito.mock(Process.class);
            Mockito.when(command.start()).thenReturn(process);
            Mockito.when(process.waitFor(10, TimeUnit.SECONDS)).thenReturn(true);
            Mockito.when(process.getInputStream()).thenReturn(new ByteArrayInputStream(outputs[context.getCount() - 1].getBytes(StandardCharsets.UTF_8)));
        });
    }

    private void assertProbe(int index, String dir) {
        assertEquals(Arrays.asList("nbdkit", "vddk", "--dump-plugin", "libdir=" + dir), commands.get(index));
    }

    @Test
    public void reportUsesOneLibraryCheckForVersionAndSupport() throws IOException {
        String root = installation("VDDK with spaces");
        doReturn(root).when(host).getVddkLibDir();
        try (MockedConstruction<ProcessBuilder> calls = plugin(LOADED, LOADED)) {
            Map<String, String> details = new HashMap<>();
            host.populateVddkHostDetails(details, true);
            assertEquals("8", details.get(Host.HOST_VDDK_VERSION));
            assertEquals("true", details.get(Host.HOST_VDDK_SUPPORT));
            assertEquals(root, details.get(Host.HOST_VDDK_LIB_DIR));
            assertEquals(1, calls.constructed().size());
            assertProbe(0, root);

            Map<String, String> noConversion = new HashMap<>();
            host.populateVddkHostDetails(noConversion, false);
            assertEquals("8", noConversion.get(Host.HOST_VDDK_VERSION));
            assertEquals("false", noConversion.get(Host.HOST_VDDK_SUPPORT));
        }
    }

    @Test
    public void readyRechecksTheLibraryAndIgnoresThePluginVersion() throws IOException {
        String root = installation("runtime");
        doReturn(root).when(host).getVddkLibDir();
        doReturn(true).when(host).isUbuntuOrDebianHost();
        doReturn(true).when(host).hostSupportsInstanceConversion();
        doReturn(false).when(host).hostSupportsOvfExport();
        doReturn("2.4.0").when(host).getHostVirtV2vVersion();
        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class);
                MockedStatic<AgentPropertiesFileHandler> properties = Mockito.mockStatic(AgentPropertiesFileHandler.class);
                MockedConstruction<ProcessBuilder> calls = plugin(LOADED, PLUGIN, "version=1.33.11\nvddk_library_version=9\n")) {
            properties.when(() -> AgentPropertiesFileHandler.getPropertyValue(AgentProperties.AGENT_SCRIPT_TIMEOUT)).thenReturn(30);
            assertReady(root, "8", true);
            assertReady(root, "", false);
            Path library = Path.of(root, "lib64", "libvixDiskLib.so.8");
            Files.delete(library);
            assertReady("", "", false);
            Files.createFile(library);
            assertReady(root, "9", true);
            doReturn(null).when(host).getVddkLibDir();
            assertReady("", "", false);
            assertEquals(3, calls.constructed().size());
        }
    }

    private void assertReady(String dir, String version, boolean supported) {
        ReadyAnswer answer = (ReadyAnswer) new LibvirtReadyCommandWrapper().execute(new ReadyCommand(1L), host);
        assertTrue(answer.getResult());
        assertEquals(dir, answer.getDetailsMap().get(Host.HOST_VDDK_LIB_DIR));
        assertEquals(version, answer.getDetailsMap().get(Host.HOST_VDDK_VERSION));
        assertEquals(Boolean.toString(supported), answer.getDetailsMap().get(Host.HOST_VDDK_SUPPORT));
    }

    @Test
    public void ignoresMissingOrMalformedLibraryVersions() throws IOException {
        String root = installation("runtime");
        for (String output : new String[] {"", "vddk 1.33.11\n", PLUGIN, "vddk_library_version= \n", "vddk_library_version=bad\n"}) {
            try (MockedConstruction<ProcessBuilder> ignored = plugin(output)) {
                assertNull(host.detectVddkVersion(root));
            }
        }
    }

    @Test
    public void rejectsFailedOrTimedOutCommandsEvenIfTheyPrintAVersion() throws Exception {
        String root = installation("runtime");
        Process failed = Mockito.mock(Process.class);
        Process timedOut = Mockito.mock(Process.class);
        Mockito.when(failed.waitFor(10, TimeUnit.SECONDS)).thenReturn(true);
        Mockito.when(failed.exitValue()).thenReturn(1);
        Mockito.when(timedOut.isAlive()).thenReturn(true);
        try (MockedConstruction<ProcessBuilder> ignored = Mockito.mockConstruction(ProcessBuilder.class, (command, context) -> {
            Process process = context.getCount() == 1 ? failed : timedOut;
            Mockito.when(process.getInputStream()).thenReturn(new ByteArrayInputStream(LOADED.getBytes(StandardCharsets.UTF_8)));
            Mockito.when(command.start()).thenReturn(process);
        })) {
            assertNull(host.detectVddkVersion(root));
            assertNull(host.detectVddkVersion(root));
            verify(timedOut).destroyForcibly();
        }
    }

    @Test
    public void usesTheEffectiveRequestDirectoryWithoutChangingTheHostDefault() throws IOException {
        String root = installation("default");
        String override = installation("override");
        doReturn(true).when(host).hostSupportsInstanceConversion();
        try (MockedConstruction<ProcessBuilder> calls = plugin(LOADED, PLUGIN, LOADED)) {
            assertFalse(host.hostSupportsVddk());
            assertTrue(calls.constructed().isEmpty());
            assertTrue(host.hostSupportsVddk(override));
            assertNull(host.getVddkLibDir());
            doReturn(root).when(host).getVddkLibDir();
            assertFalse(host.hostSupportsVddk(folder.newFolder().getPath()));
            assertFalse(host.hostSupportsVddk(override));
            assertTrue(host.hostSupportsVddk("  "));
            assertEquals(3, calls.constructed().size());
            assertProbe(0, override);
            assertProbe(1, override);
            assertProbe(2, root);
        }
    }
}
