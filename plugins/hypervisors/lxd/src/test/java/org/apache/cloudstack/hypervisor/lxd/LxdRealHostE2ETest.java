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

package org.apache.cloudstack.hypervisor.lxd;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckHealthCommand;
import com.cloud.agent.api.GetHostStatsAnswer;
import com.cloud.agent.api.GetHostStatsCommand;
import com.cloud.agent.api.GetStorageStatsAnswer;
import com.cloud.agent.api.GetStorageStatsCommand;
import com.cloud.agent.api.GetVmStatsAnswer;
import com.cloud.agent.api.GetVmStatsCommand;
import com.cloud.agent.api.GetVncPortCommand;
import com.cloud.agent.api.PingRoutingCommand;
import com.cloud.agent.api.PlugNicCommand;
import com.cloud.agent.api.StartCommand;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.agent.api.StopCommand;
import com.cloud.agent.api.UnPlugNicCommand;
import com.cloud.agent.api.storage.DestroyCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.host.Host;
import com.cloud.resource.ServerResource;
import com.cloud.storage.Storage;
import com.cloud.storage.StoragePool;
import com.cloud.storage.Volume;
import com.cloud.vm.VirtualMachine;

import org.apache.cloudstack.hypervisor.lxd.discoverer.LxdServerDiscoverer;
import org.apache.cloudstack.hypervisor.lxd.resource.LxdResource;
import org.apache.cloudstack.hypervisor.lxd.storage.LxdStorageAdaptor;
import org.apache.cloudstack.storage.command.AttachCommand;
import org.apache.cloudstack.storage.command.DettachCommand;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.mockito.Mockito;

import java.net.URI;
import java.util.Collections;
import java.util.Map;

/**
 * End-to-End test against a real local LXD/Incus daemon.
 * Enable with: -Dlxd.e2e=true
 */
public class LxdRealHostE2ETest {
    @Test
    public void testRealLxdHostDiscoveryStatsStorageAndContainerLifecycle() throws Exception {
        Assume.assumeTrue("Skipping live LXD E2E test (enable with -Dlxd.e2e=true)", Boolean.getBoolean("lxd.e2e"));

        // 1. Discoverer -> real LxdResource
        LxdServerDiscoverer discoverer = new LxdServerDiscoverer();
        Map<? extends ServerResource, Map<String, String>> discovered = discoverer.find(
                100L, 10L, 20L, URI.create("https://127.0.0.1:8443"), "root", null, Collections.emptyList());
        Assert.assertEquals(1, discovered.size());
        LxdResource resource = (LxdResource) discovered.keySet().iterator().next();

        // 2. Initialize & Health Check
        StartupCommand[] startup = resource.initialize();
        Assert.assertNotNull(startup);
        Assert.assertTrue(startup[0] instanceof StartupRoutingCommand);
        StartupRoutingCommand routingCmd = (StartupRoutingCommand) startup[0];
        Assert.assertTrue(routingCmd.getCpus() > 0);
        Assert.assertTrue(routingCmd.getMemory() > 0);

        Answer healthAns = resource.executeRequest(new CheckHealthCommand());
        Assert.assertTrue("LXD daemon health check failed", healthAns.getResult());

        // 3. Host & Storage Stats
        Answer hostStats = resource.executeRequest(new GetHostStatsCommand(routingCmd.getGuid(), "lxd-host", 1L));
        Assert.assertTrue(hostStats instanceof GetHostStatsAnswer);
        Assert.assertTrue(hostStats.getResult());
        Assert.assertTrue(((GetHostStatsAnswer) hostStats).getTotalMemoryKBs() > 0);

        Answer storageStats = resource.executeRequest(new GetStorageStatsCommand("default", Storage.StoragePoolType.Filesystem, "default"));
        Assert.assertTrue(storageStats instanceof GetStorageStatsAnswer);
        Assert.assertTrue(storageStats.getResult());
        Assert.assertTrue(((GetStorageStatsAnswer) storageStats).getCapacityBytes() > 0);

        // 4. Ping & Existing Container Telemetry (if any running)
        PingRoutingCommand ping = (PingRoutingCommand) resource.getCurrentStatus(1L);
        Assert.assertNotNull(ping.getHostVmStateReport());
        if (ping.getHostVmStateReport().containsKey("i-2-100-VM")) {
            Answer vmStats = resource.executeRequest(new GetVmStatsCommand(
                    Collections.singletonList("i-2-100-VM"), routingCmd.getGuid(), "lxd-host"));
            Assert.assertTrue(vmStats instanceof GetVmStatsAnswer);
            Assert.assertNotNull(((GetVmStatsAnswer) vmStats).getVmStatsMap().get("i-2-100-VM"));
        }

        // 5. Real Storage Volume Lifecycle on 'default' pool
        LxdStorageAdaptor storage = new LxdStorageAdaptor("default", "dir");
        String volName = "e2e-cs-vol-" + System.currentTimeMillis();
        try {
            Assert.assertTrue("createVolume failed", storage.createVolume(volName, 10L * 1024L * 1024L));
            Assert.assertTrue("createSnapshot failed", storage.createSnapshot(volName, "snap1"));
            Assert.assertTrue("deleteSnapshot failed", storage.deleteSnapshot(volName, "snap1"));

            // 6. Real Container Lifecycle (create, cloud-init, plug/unplug NIC, attach/detach volume, stop, destroy)
            String vmName = "e2e-cs-vm-" + System.currentTimeMillis();
            VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
            Mockito.when(vmTO.getName()).thenReturn(vmName);
            Mockito.when(vmTO.getCpus()).thenReturn(1);
            Mockito.when(vmTO.getMaxRam()).thenReturn(256L * 1024L * 1024L);
            Mockito.when(vmTO.getOs()).thenReturn("Alpine Linux");

            Host host = Mockito.mock(Host.class);
            try {
                Answer startAns = resource.executeRequest(new StartCommand(vmTO, host, false));
                Assert.assertTrue("StartCommand failed: " + startAns.getDetails(), startAns.getResult());

                Answer vncAns = resource.executeRequest(new GetVncPortCommand(1L, vmName));
                Assert.assertTrue("GetVncPortCommand failed on running container", vncAns.getResult());

                NicTO nic = Mockito.mock(NicTO.class);
                Mockito.when(nic.getDeviceId()).thenReturn(0);
                Mockito.when(nic.getName()).thenReturn("lxdbr0");
                Mockito.when(nic.getMac()).thenReturn("02:00:aa:bb:cc:dd");
                Assert.assertTrue("PlugNicCommand failed", resource.executeRequest(new PlugNicCommand(nic, vmName, VirtualMachine.Type.User)).getResult());

                DiskTO disk = Mockito.mock(DiskTO.class);
                Mockito.when(disk.getDiskSeq()).thenReturn(1L);
                Mockito.when(disk.getPath()).thenReturn(volName);
                Assert.assertTrue("AttachCommand failed", resource.executeRequest(new AttachCommand(disk, vmName)).getResult());
                Assert.assertTrue("DettachCommand failed", resource.executeRequest(new DettachCommand(disk, vmName)).getResult());

                Assert.assertTrue("UnPlugNicCommand failed", resource.executeRequest(new UnPlugNicCommand(nic, vmName)).getResult());
                Assert.assertTrue("StopCommand failed", resource.executeRequest(new StopCommand(vmName, false, false)).getResult());
            } finally {
                StoragePool mockPool = Mockito.mock(StoragePool.class);
                Mockito.when(mockPool.getPoolType()).thenReturn(Storage.StoragePoolType.Filesystem);
                Volume mockVol = Mockito.mock(Volume.class);
                Answer destroyAns = resource.executeRequest(new DestroyCommand(mockPool, mockVol, vmName));
                Assert.assertTrue("DestroyCommand failed: " + destroyAns.getDetails(), destroyAns.getResult());
            }
        } finally {
            storage.deleteVolume(volName);
        }
    }

    @Test
    public void testRealSystemVmBootAndCmdlineInjection() throws Exception {
        Assume.assumeTrue("Skipping live LXD E2E test (enable with -Dlxd.e2e=true)", Boolean.getBoolean("lxd.e2e"));

        LxdServerDiscoverer discoverer = new LxdServerDiscoverer();
        Map<? extends ServerResource, Map<String, String>> discovered = discoverer.find(
                100L, 10L, 20L, URI.create("https://127.0.0.1:8443"), "root", null, Collections.emptyList());
        LxdResource resource = (LxdResource) discovered.keySet().iterator().next();

        String sysVmName = "r-e2e-sysvm-" + System.currentTimeMillis();
        String expectedBootArgs = "template=domP type=router name=" + sysVmName + " eth0ip=10.0.4.200";

        DataTO rootTemplate = Mockito.mock(DataTO.class);
        Mockito.when(rootTemplate.getPath()).thenReturn("systemvm-lxd-24.0.0.0");
        DiskTO rootDisk = Mockito.mock(DiskTO.class);
        Mockito.when(rootDisk.getType()).thenReturn(Volume.Type.ROOT);
        Mockito.when(rootDisk.getData()).thenReturn(rootTemplate);

        NicTO nic = Mockito.mock(NicTO.class);
        Mockito.when(nic.getDeviceId()).thenReturn(0);
        Mockito.when(nic.getName()).thenReturn("lxdbr0");
        Mockito.when(nic.getMac()).thenReturn("02:00:bb:cc:dd:ee");

        VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getName()).thenReturn(sysVmName);
        Mockito.when(vmTO.getType()).thenReturn(VirtualMachine.Type.DomainRouter);
        Mockito.when(vmTO.getCpus()).thenReturn(1);
        Mockito.when(vmTO.getMaxRam()).thenReturn(512L * 1024L * 1024L);
        Mockito.when(vmTO.getBootArgs()).thenReturn(expectedBootArgs);
        Mockito.when(vmTO.getDisks()).thenReturn(new DiskTO[] {rootDisk});
        Mockito.when(vmTO.getNics()).thenReturn(new NicTO[] {nic});

        Host host = Mockito.mock(Host.class);
        try {
            Answer startAns = resource.executeRequest(new StartCommand(vmTO, host, false));
            Assert.assertTrue("SystemVM StartCommand failed: " + startAns.getDetails(), startAns.getResult());

            Process p = new ProcessBuilder("lxc", "exec", sysVmName, "--", "cat", "/var/cache/cloud/cmdline").start();
            p.getOutputStream().close();
            String cmdline = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
            Assert.assertEquals(0, p.waitFor());
            Assert.assertEquals(expectedBootArgs, cmdline);
        } finally {
            StoragePool mockPool = Mockito.mock(StoragePool.class);
            Mockito.when(mockPool.getPoolType()).thenReturn(Storage.StoragePoolType.Filesystem);
            Volume mockVol = Mockito.mock(Volume.class);
            resource.executeRequest(new StopCommand(sysVmName, false, true));
            Answer destroyAns = resource.executeRequest(new DestroyCommand(mockPool, mockVol, sysVmName));
            Assert.assertTrue("SystemVM DestroyCommand failed: " + destroyAns.getDetails(), destroyAns.getResult());
        }
    }
}

