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

package org.apache.cloudstack.hypervisor.lxd.resource;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.GetHostStatsAnswer;
import com.cloud.agent.api.GetHostStatsCommand;
import com.cloud.agent.api.GetStorageStatsAnswer;
import com.cloud.agent.api.GetStorageStatsCommand;
import com.cloud.agent.api.GetVmStatsAnswer;
import com.cloud.agent.api.GetVmStatsCommand;
import com.cloud.agent.api.GetVncPortAnswer;
import com.cloud.agent.api.GetVncPortCommand;
import com.cloud.agent.api.MigrateAnswer;
import com.cloud.agent.api.MigrateCommand;
import com.cloud.agent.api.PlugNicAnswer;
import com.cloud.agent.api.PlugNicCommand;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.api.SecurityGroupRuleAnswer;
import com.cloud.agent.api.SecurityGroupRulesCmd;
import com.cloud.agent.api.StartAnswer;
import com.cloud.agent.api.StartCommand;
import com.cloud.agent.api.StopAnswer;
import com.cloud.agent.api.StopCommand;
import com.cloud.agent.api.UnPlugNicAnswer;
import com.cloud.agent.api.UnPlugNicCommand;
import com.cloud.agent.api.storage.DestroyCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.host.Host;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.storage.Storage;
import com.cloud.vm.VirtualMachine;

import org.apache.cloudstack.hypervisor.lxd.client.LxdClient;
import org.apache.cloudstack.hypervisor.lxd.storage.LxdStorageAdaptor;
import org.apache.cloudstack.storage.command.AttachAnswer;
import org.apache.cloudstack.storage.command.AttachCommand;
import org.apache.cloudstack.storage.command.CreateObjectAnswer;
import org.apache.cloudstack.storage.command.CreateObjectCommand;
import org.apache.cloudstack.storage.command.DettachAnswer;
import org.apache.cloudstack.storage.command.DettachCommand;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import javax.naming.ConfigurationException;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class LxdResourceTest {
    private LxdResource lxdResource;
    private LxdClient mockClient;
    private LxdStorageAdaptor mockStorage;

    @Before
    public void setUp() throws ConfigurationException {
        lxdResource = new LxdResource();
        mockClient = Mockito.mock(LxdClient.class);
        mockStorage = Mockito.mock(LxdStorageAdaptor.class);
        lxdResource.setLxdClient(mockClient);
        lxdResource.setStorageAdaptor(mockStorage);

        Map<String, Object> params = new HashMap<>();
        params.put("guid", "lxd-host-1");
        params.put("ipaddress", "10.0.0.10");
        params.put("url", "https://10.0.0.10:8443");
        lxdResource.configure("lxd-test-resource", params);
    }

    @Test
    public void testGetHypervisorType() {
        Assert.assertEquals(HypervisorType.LXD, lxdResource.getHypervisorType());
    }

    @Test
    public void testExecuteReadyCommand() {
        ReadyCommand cmd = new ReadyCommand();
        Answer answer = lxdResource.executeRequest(cmd);
        Assert.assertTrue(answer.getResult());
    }

    @Test
    public void testExecuteStartAndStopCommand() {
        VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getName()).thenReturn("v-123-VM");
        Mockito.when(vmTO.getCpus()).thenReturn(2);
        Mockito.when(vmTO.getMaxRam()).thenReturn(1024L * 1024L * 1024L);

        Mockito.when(mockClient.createContainer(Mockito.anyString(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyLong())).thenReturn(true);
        Mockito.when(mockClient.startContainer("v-123-VM")).thenReturn(true);
        Mockito.when(mockClient.stopContainer("v-123-VM", false)).thenReturn(true);

        Host host = Mockito.mock(Host.class);
        Mockito.when(host.getPrivateIpAddress()).thenReturn("10.0.0.10");

        StartCommand startCmd = new StartCommand(vmTO, host, false);
        Answer startAnswer = lxdResource.executeRequest(startCmd);
        Assert.assertTrue(startAnswer instanceof StartAnswer);
        Assert.assertTrue(startAnswer.getResult());

        StopCommand stopCmd = new StopCommand("v-123-VM", false, true);
        Answer stopAnswer = lxdResource.executeRequest(stopCmd);
        Assert.assertTrue(stopAnswer instanceof StopAnswer);
        Assert.assertTrue(stopAnswer.getResult());
    }

    @Test
    public void testExecuteStartFailurePropagates() {
        VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getName()).thenReturn("v-fail-VM");
        Mockito.when(vmTO.getCpus()).thenReturn(1);
        Mockito.when(vmTO.getMaxRam()).thenReturn(512L * 1024L * 1024L);
        Mockito.when(mockClient.createContainer(Mockito.anyString(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyLong())).thenReturn(false);

        Host host = Mockito.mock(Host.class);
        StartCommand startCmd = new StartCommand(vmTO, host, false);
        Answer startAnswer = lxdResource.executeRequest(startCmd);
        Assert.assertFalse(startAnswer.getResult());
    }

    @Test
    public void testExecuteDestroyCommand() {
        Mockito.when(mockClient.deleteContainer("v-123-VM")).thenReturn(true);
        com.cloud.storage.StoragePool mockPool = Mockito.mock(com.cloud.storage.StoragePool.class);
        Mockito.when(mockPool.getPoolType()).thenReturn(Storage.StoragePoolType.Filesystem);
        com.cloud.storage.Volume mockVol = Mockito.mock(com.cloud.storage.Volume.class);
        DestroyCommand cmd = new DestroyCommand(mockPool, mockVol, "v-123-VM");
        Answer answer = lxdResource.executeRequest(cmd);
        Assert.assertTrue(answer.getResult());
    }

    @Test
    public void testExecuteMigrateCommand() {
        VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getName()).thenReturn("v-123-VM");
        Mockito.when(mockClient.migrateContainer("v-123-VM", "10.0.0.11")).thenReturn(true);

        MigrateCommand migrateCmd = new MigrateCommand("v-123-VM", "10.0.0.11", false, vmTO, false);
        Answer answer = lxdResource.executeRequest(migrateCmd);
        Assert.assertTrue(answer instanceof MigrateAnswer);
        Assert.assertTrue(answer.getResult());
    }

    @Test
    public void testExecutePlugAndUnplugNicCommand() {
        NicTO nicTO = Mockito.mock(NicTO.class);
        Mockito.when(nicTO.getDeviceId()).thenReturn(0);
        Mockito.when(nicTO.getName()).thenReturn("cloudbr0");
        Mockito.when(nicTO.getMac()).thenReturn("02:00:11:22:33:44");

        Mockito.when(mockClient.plugNic("v-123-VM", "eth0", "cloudbr0", "02:00:11:22:33:44", null)).thenReturn(true);
        Mockito.when(mockClient.unplugNic("v-123-VM", "eth0")).thenReturn(true);

        PlugNicCommand plugCmd = new PlugNicCommand(nicTO, "v-123-VM", VirtualMachine.Type.User);
        Answer plugAnswer = lxdResource.executeRequest(plugCmd);
        Assert.assertTrue(plugAnswer instanceof PlugNicAnswer);
        Assert.assertTrue(plugAnswer.getResult());

        Mockito.when(nicTO.getBroadcastUri()).thenReturn(URI.create("vlan://100"));
        Mockito.when(mockClient.plugNic("v-123-VM", "eth0", "cloudbr0", "02:00:11:22:33:44", "100")).thenReturn(true);
        Answer vlanPlugAnswer = lxdResource.executeRequest(plugCmd);
        Assert.assertTrue(vlanPlugAnswer.getResult());

        UnPlugNicCommand unplugCmd = new UnPlugNicCommand(nicTO, "v-123-VM");
        Answer unplugAnswer = lxdResource.executeRequest(unplugCmd);
        Assert.assertTrue(unplugAnswer instanceof UnPlugNicAnswer);
        Assert.assertTrue(unplugAnswer.getResult());
    }

    @Test
    public void testExecuteSystemVmBootArgsAndSecurityGroup() {
        VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getName()).thenReturn("r-10-VM");
        Mockito.when(vmTO.getType()).thenReturn(VirtualMachine.Type.DomainRouter);
        Mockito.when(vmTO.getCpus()).thenReturn(1);
        Mockito.when(vmTO.getMaxRam()).thenReturn(256L * 1024L * 1024L);
        Mockito.when(vmTO.getBootArgs()).thenReturn("template=domP type=router");

        Mockito.when(mockClient.createContainer(Mockito.anyString(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyLong())).thenReturn(true);
        Mockito.when(mockClient.configureSystemVm("r-10-VM")).thenReturn(true);
        Mockito.when(mockClient.pushFile("r-10-VM", "template=domP type=router", "/var/cache/cloud/cmdline")).thenReturn(true);
        Mockito.when(mockClient.startContainer("r-10-VM")).thenReturn(true);

        Host host = Mockito.mock(Host.class);
        Answer startAnswer = lxdResource.executeRequest(new StartCommand(vmTO, host, false));
        Assert.assertTrue(startAnswer.getResult());
        Mockito.verify(mockClient).configureSystemVm("r-10-VM");
        Mockito.verify(mockClient).pushFile("r-10-VM", "template=domP type=router", "/var/cache/cloud/cmdline");

        SecurityGroupRulesCmd sgCmd = Mockito.mock(SecurityGroupRulesCmd.class);
        Mockito.when(sgCmd.getVmName()).thenReturn("i-2-5-VM");
        Mockito.when(sgCmd.getGuestIp()).thenReturn("10.1.1.25");
        SecurityGroupRulesCmd.IpPortAndProto rule = new SecurityGroupRulesCmd.IpPortAndProto("tcp", 22, 22, new String[] {"0.0.0.0/0"});
        Mockito.when(sgCmd.getIngressRuleSet()).thenReturn(Collections.singletonList(rule));
        Mockito.when(sgCmd.getEgressRuleSet()).thenReturn(Collections.emptyList());
        Mockito.when(mockClient.applySecurityGroupRules(
                Mockito.eq("i-2-5-VM"), Mockito.eq("eth0"), Mockito.eq("10.1.1.25"), Mockito.anyList(), Mockito.anyList())).thenReturn(true);

        Answer sgAns = lxdResource.executeRequest(sgCmd);
        Assert.assertTrue(sgAns instanceof SecurityGroupRuleAnswer);
        Assert.assertTrue(sgAns.getResult());
    }

    @Test
    public void testExecuteAttachAndDettachFailurePropagates() {
        DiskTO diskTO = Mockito.mock(DiskTO.class);
        Mockito.when(diskTO.getDiskSeq()).thenReturn(1L);
        Mockito.when(diskTO.getPath()).thenReturn("vol-123");

        Mockito.when(mockStorage.getPoolName()).thenReturn("default");
        Mockito.when(mockClient.attachVolume(Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString())).thenReturn(true);
        Mockito.when(mockClient.detachVolume("v-123-VM", "disk1")).thenReturn(false);

        AttachCommand attachCmd = new AttachCommand(diskTO, "v-123-VM");
        Answer attachAnswer = lxdResource.executeRequest(attachCmd);
        Assert.assertTrue(attachAnswer instanceof AttachAnswer);
        Assert.assertTrue(attachAnswer.getResult());

        DettachCommand dettachCmd = new DettachCommand(diskTO, "v-123-VM");
        Answer dettachAnswer = lxdResource.executeRequest(dettachCmd);
        Assert.assertTrue(dettachAnswer instanceof DettachAnswer);
        Assert.assertFalse(dettachAnswer.getResult());
    }

    @Test
    public void testExecuteCreateObjectCommand() {
        DataTO dataTO = Mockito.mock(DataTO.class);
        Mockito.when(dataTO.getId()).thenReturn(100L);
        Mockito.when(dataTO.getPath()).thenReturn("vol-100");
        Mockito.when(mockStorage.createSnapshot("vol-100", "snap-100")).thenReturn(true);

        CreateObjectCommand createObjCmd = new CreateObjectCommand(dataTO);
        Answer snapAnswer = lxdResource.executeRequest(createObjCmd);
        Assert.assertTrue(snapAnswer instanceof CreateObjectAnswer);
        Assert.assertTrue(snapAnswer.getResult());
    }

    @Test
    public void testExecuteGetVncPortCommandChecksRunningState() {
        LxdClient.ContainerInfo stopped = new LxdClient.ContainerInfo("v-123-VM", "Stopped", 1, 512, "ubuntu:22.04");
        Mockito.when(mockClient.getContainer("v-123-VM")).thenReturn(stopped);
        Answer stoppedAns = lxdResource.executeRequest(new GetVncPortCommand(1L, "v-123-VM"));
        Assert.assertFalse(stoppedAns.getResult());

        LxdClient.ContainerInfo running = new LxdClient.ContainerInfo("v-123-VM", "Running", 1, 512, "ubuntu:22.04");
        Mockito.when(mockClient.getContainer("v-123-VM")).thenReturn(running);
        Answer runningAns = lxdResource.executeRequest(new GetVncPortCommand(1L, "v-123-VM"));
        Assert.assertTrue(runningAns instanceof GetVncPortAnswer);
        Assert.assertTrue(runningAns.getResult());
        Assert.assertEquals("10.0.0.10", ((GetVncPortAnswer) runningAns).getAddress());
    }

    @Test
    public void testExecuteStatsCommands() {
        LxdClient.HostResources res = new LxdClient.HostResources();
        res.setCpus(8);
        res.setTotalMemoryBytes(16L * 1024 * 1024 * 1024);
        res.setFreeMemoryBytes(8L * 1024 * 1024 * 1024);
        Mockito.when(mockClient.getHostResources()).thenReturn(res);

        Answer hostStatsAns = lxdResource.executeRequest(new GetHostStatsCommand("guid", "host", 1L));
        Assert.assertTrue(hostStatsAns instanceof GetHostStatsAnswer);
        Assert.assertTrue(hostStatsAns.getResult());

        LxdClient.ContainerInfo info = new LxdClient.ContainerInfo("v-123-VM", "Running", 2, 1024, "ubuntu:22.04");
        info.setMemoryUsageBytes(256L * 1024 * 1024);
        Mockito.when(mockClient.listContainers()).thenReturn(Collections.singletonMap("v-123-VM", info));

        GetVmStatsCommand vmStatsCmd = new GetVmStatsCommand(Collections.singletonList("v-123-VM"), "guid", "host");
        Answer vmStatsAns = lxdResource.executeRequest(vmStatsCmd);
        Assert.assertTrue(vmStatsAns instanceof GetVmStatsAnswer);
        Assert.assertTrue(vmStatsAns.getResult());
        Assert.assertNotNull(((GetVmStatsAnswer) vmStatsAns).getVmStatsMap().get("v-123-VM"));

        Mockito.when(mockStorage.getPoolStats()).thenReturn(new long[] {100000L, 25000L});
        GetStorageStatsCommand storageCmd = new GetStorageStatsCommand("uuid", Storage.StoragePoolType.Filesystem, "default");
        Answer storageAns = lxdResource.executeRequest(storageCmd);
        Assert.assertTrue(storageAns instanceof GetStorageStatsAnswer);
        Assert.assertTrue(storageAns.getResult());
        Assert.assertEquals(100000L, ((GetStorageStatsAnswer) storageAns).getCapacityBytes());
    }

    @Test
    public void testInitializeReportsCpuArchitectureForArm64AndAmd64() {
        LxdClient.HostResources armRes = new LxdClient.HostResources();
        armRes.setCpus(4);
        armRes.setTotalMemoryBytes(4L * 1024 * 1024 * 1024);
        armRes.setArchitecture("aarch64");
        Mockito.when(mockClient.getHostResources()).thenReturn(armRes);

        com.cloud.agent.api.StartupCommand[] armCmds = lxdResource.initialize();
        Assert.assertEquals(1, armCmds.length);
        Assert.assertEquals("aarch64", ((com.cloud.agent.api.StartupRoutingCommand) armCmds[0]).getCpuArch());

        LxdClient.HostResources x64Res = new LxdClient.HostResources();
        x64Res.setCpus(8);
        x64Res.setTotalMemoryBytes(8L * 1024 * 1024 * 1024);
        x64Res.setArchitecture("x86_64");
        Mockito.when(mockClient.getHostResources()).thenReturn(x64Res);

        com.cloud.agent.api.StartupCommand[] x64Cmds = lxdResource.initialize();
        Assert.assertEquals("x86_64", ((com.cloud.agent.api.StartupRoutingCommand) x64Cmds[0]).getCpuArch());
    }
}
