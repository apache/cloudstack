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
package com.cloud.hypervisor.kvm.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.reflections.Reflections;

import com.cloud.agent.api.to.DiskTO;
import com.cloud.host.Host;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.utils.exception.CloudRuntimeException;

public class OntapFcStorageAdaptorTest {

    private static final String WWID_A = "600a098078304d2d383f2f6b45734a54";
    private static final String WWID_B = "600a0980783046414e4b4e6b41635a78";
    private static final String OTHER_VENDOR_WWID = "36000d310012345678901234567890123";
    private static final String TARGET_WWPN = "20:00:00:a0:98:aa:bb:01";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path fcHostRoot;
    private Path scsiHostRoot;
    private Path sysBlock;
    private Path devices;
    private Path byId;
    private Path devRoot;

    @Before
    public void setUp() throws IOException {
        Path sys = tmp.getRoot().toPath().resolve("sys");
        fcHostRoot = sys.resolve("class/fc_host");
        scsiHostRoot = sys.resolve("class/scsi_host");
        sysBlock = sys.resolve("block");
        devices = sys.resolve("devices");
        devRoot = tmp.getRoot().toPath().resolve("dev");
        byId = devRoot.resolve("disk/by-id");
        Files.createDirectories(fcHostRoot);
        Files.createDirectories(scsiHostRoot);
        Files.createDirectories(sysBlock);
        Files.createDirectories(devices);
        Files.createDirectories(byId);
    }

    // ----------------------------------------------------------------- fixtures

    private TestAdaptor adaptor(int waitTries) {
        return new TestAdaptor(fcHostRoot, scsiHostRoot, sysBlock, byId, waitTries, 0L);
    }

    private void addFcHost(String name, String portState, String portName) throws IOException {
        Path host = Files.createDirectories(fcHostRoot.resolve(name));
        write(host.resolve("port_state"), portState);
        write(host.resolve("port_name"), portName);
    }

    /** A SCSI disk reached through {@code hostN}. Pass an fc_host name to make it FC-backed. */
    private Path addScsiDisk(String kernelName, String scsiHost) throws IOException {
        Path target = Files.createDirectories(devices.resolve(scsiHost).resolve("target" + kernelName + ":0:0")
                .resolve(kernelName + ":0:0:1"));
        write(target.resolve("delete"), "0");
        Files.createDirectories(sysBlock.resolve(kernelName));
        Files.createSymbolicLink(sysBlock.resolve(kernelName).resolve("device"), target);
        return target;
    }

    private void addFcScsiDisk(String kernelName, String fcHostName) throws IOException {
        Files.createDirectories(fcHostRoot.resolve(fcHostName));
        addScsiDisk(kernelName, fcHostName);
    }

    /** A device-mapper multipath map with the given slave disks. */
    private void addMultipathMap(String dmName, String mapName, String wwid, String... slaves) throws IOException {
        Path dm = Files.createDirectories(sysBlock.resolve(dmName));
        write(dm.resolve("dm").resolve("name"), mapName, true);
        write(dm.resolve("dm").resolve("uuid"), "mpath-" + wwid, true);
        for (String slave : slaves) {
            Files.createDirectories(dm.resolve("slaves").resolve(slave));
        }
        // The by-id name resolves to the dm device, so its kernel name is dmName.
        Path target = Files.createDirectories(devRoot.resolve(dmName));
        Files.createSymbolicLink(byId.resolve("wwn-0x" + wwid), target);
    }

    /** A plain (non-multipath) LUN path, whose by-id name resolves to its own kernel device. */
    private void addPlainByIdLink(String wwid, String kernelName) throws IOException {
        Path target = Files.createDirectories(devRoot.resolve(kernelName));
        Files.createSymbolicLink(byId.resolve("wwn-0x" + wwid), target);
    }

    private static void write(Path file, String content) throws IOException {
        write(file, content, false);
    }

    private static void write(Path file, String content, boolean createParents) throws IOException {
        if (createParents) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static String volumePath(String wwid) {
        return "/" + TARGET_WWPN + "/" + wwid;
    }

    /**
     * KVMStoragePoolManager discovers adaptors by a Reflections scan of its package, instantiates each concrete
     * class through its no-arg constructor and keys it on getStoragePoolType(). An unregistered OntapFC pool would
     * silently fall back to LibvirtStorageAdaptor, so this reproduces the discovery preconditions directly.
     */
    @Test
    public void adaptorSatisfiesThePoolManagerDiscoveryContract() throws ReflectiveOperationException {
        String scannedPackage = KVMStoragePoolManager.class.getPackage().getName();
        Set<Class<? extends StorageAdaptor>> discovered = new Reflections(scannedPackage).getSubTypesOf(StorageAdaptor.class);

        assertTrue(discovered.contains(OntapFcStorageAdaptor.class));
        assertFalse(Modifier.isAbstract(OntapFcStorageAdaptor.class.getModifiers()));
        StorageAdaptor registered = OntapFcStorageAdaptor.class.getDeclaredConstructor().newInstance();
        assertEquals(StoragePoolType.OntapFC, registered.getStoragePoolType());
        // Same rule as the iSCSI adaptor: device logic must not be inherited from the by-path iSCSI adaptor.
        assertEquals(Object.class, OntapFcStorageAdaptor.class.getSuperclass());
    }

    // ----------------------------------------------------------------- (a) pool type and creation

    @Test
    public void poolTypeIsOntapFc() {
        assertEquals(StoragePoolType.OntapFC, adaptor(1).getStoragePoolType());
    }

    @Test
    public void createStoragePoolReportsDiscoveredWwpnsAsHostDetail() throws IOException {
        addFcHost("host1", "Online", "0x10000000c9aabb02");
        addFcHost("host0", "Online", "0x10000000c9aabb01");
        TestAdaptor adaptor = adaptor(1);

        KVMStoragePool pool = adaptor.createStoragePool("fc-pool-uuid", TARGET_WWPN, 0, null, null,
                StoragePoolType.OntapFC, null, true);

        assertEquals(StoragePoolType.OntapFC, pool.getType());
        assertEquals("10:00:00:00:c9:aa:bb:01,10:00:00:00:c9:aa:bb:02", pool.getDetails().get(Host.HOST_FC_WWPNS));
        assertSame(pool, adaptor.getStoragePool("fc-pool-uuid"));
    }

    @Test
    public void createStoragePoolWithoutOnlinePortsStillCreatesPoolWithoutWwpns() throws IOException {
        addFcHost("host0", "Offline", "0x10000000c9aabb01");

        KVMStoragePool pool = adaptor(1).createStoragePool("fc-pool-uuid", TARGET_WWPN, 0, null, null,
                StoragePoolType.OntapFC, null, true);

        assertNotNull(pool);
        assertTrue(pool.getDetails().isEmpty());
    }

    // ----------------------------------------------------------------- T4.1a discovery

    @Test
    public void discoverOnlineFcWwpnsReturnsOnlineSortedDedupedPorts() throws IOException {
        addFcHost("host0", "Online", "0x10000000c9aabb02");
        addFcHost("host1", "Online", "0x10000000c9aabb01");
        addFcHost("host2", "Offline", "0x10000000c9aabb03");
        addFcHost("host3", "Online", "0x10000000C9AABB01");
        addFcHost("host4", "Online", "not-a-wwpn");

        List<String> wwpns = adaptor(1).discoverOnlineFcWwpns(fcHostRoot);

        assertEquals(List.of("10:00:00:00:c9:aa:bb:01", "10:00:00:00:c9:aa:bb:02"), wwpns);
    }

    @Test
    public void discoverOnlineFcWwpnsReturnsEmptyWhenFcRootIsMissing() {
        List<String> wwpns = adaptor(1).discoverOnlineFcWwpns(devRoot.resolve("no-such-fc-root"));

        assertTrue(wwpns.isEmpty());
    }

    @Test
    public void normalizeWwpnAcceptsSysfsAndColonFormsAndRejectsOtherValues() {
        assertEquals("10:00:00:00:c9:aa:bb:01", OntapFcStorageAdaptor.normalizeWwpn("0x10000000C9AABB01"));
        assertEquals("10:00:00:00:c9:aa:bb:01", OntapFcStorageAdaptor.normalizeWwpn(" 10:00:00:00:C9:AA:BB:01 "));
        assertNull(OntapFcStorageAdaptor.normalizeWwpn("0x1234"));
        assertNull(OntapFcStorageAdaptor.normalizeWwpn("zz00000000000000"));
        assertNull(OntapFcStorageAdaptor.normalizeWwpn(null));
    }

    // ----------------------------------------------------------------- (b) path parser

    @Test
    public void parseVolumePathAcceptsWwpnAndNetAppWwid() {
        String[] parsed = adaptor(1).parseVolumePath(volumePath(WWID_A));

        assertEquals(TARGET_WWPN, parsed[0]);
        assertEquals(WWID_A, parsed[1]);
    }

    @Test
    public void parseVolumePathRejectsMalformedPaths() {
        TestAdaptor adaptor = adaptor(1);
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath(null));
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath(TARGET_WWPN + "/" + WWID_A));
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath("/" + TARGET_WWPN + "/" + WWID_A + "/extra"));
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath("/20:00:00:a0:98/" + WWID_A));
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath("/iqn.1992-08.com.netapp:sn.1/" + WWID_A));
        assertThrows(CloudRuntimeException.class, () -> adaptor.parseVolumePath(volumePath(OTHER_VENDOR_WWID)));
    }

    // ----------------------------------------------------------------- (c) NAA ownership guard

    @Test
    public void ownershipGuardClaimsOnlyNetAppLunPathsUnderByIdRoot() {
        TestAdaptor adaptor = adaptor(1);
        String prefix = byId + "/wwn-0x";

        assertTrue(adaptor.isOntapDevicePath(prefix + WWID_A));
        assertFalse(adaptor.isOntapDevicePath(prefix + WWID_A + "-part1"));
        assertFalse(adaptor.isOntapDevicePath(prefix + OTHER_VENDOR_WWID));
        assertFalse(adaptor.isOntapDevicePath("/dev/mapper/3" + WWID_A));
        assertFalse(adaptor.isOntapDevicePath(null));
    }

    // ----------------------------------------------------------------- (h) FC-only rescan

    @Test
    public void rescanWritesOnlyScsiHostsBackedByAnFcHba() throws IOException {
        Files.createDirectories(fcHostRoot.resolve("host3"));
        Path fcScan = Files.createDirectories(scsiHostRoot.resolve("host3")).resolve("scan");
        Path otherScan = Files.createDirectories(scsiHostRoot.resolve("host7")).resolve("scan");
        write(fcScan, "");
        write(otherScan, "untouched");

        adaptor(1).rescanFcHosts();

        assertEquals("- - -", read(fcScan));
        assertEquals("untouched", read(otherScan));
    }

    // ----------------------------------------------------------------- connect and bounded poll

    @Test
    public void connectSucceedsWhenDeviceAppears() {
        TestAdaptor adaptor = adaptor(3);
        adaptor.size = 4096L;

        assertTrue(adaptor.connectPhysicalDisk(volumePath(WWID_A), null, null, false));
    }

    @Test
    public void connectFailsAfterBoundedPollWithoutSleepingPastTheBound() {
        TestAdaptor adaptor = adaptor(3);
        adaptor.size = 0L;

        assertFalse(adaptor.connectPhysicalDisk(volumePath(WWID_A), null, null, false));

        assertEquals(3, adaptor.sizeChecks);
    }

    @Test
    public void connectRejectsMalformedVolumePathBeforeTouchingTheHost() {
        TestAdaptor adaptor = adaptor(3);

        assertThrows(CloudRuntimeException.class,
                () -> adaptor.connectPhysicalDisk("/iqn.1992-08.com.netapp:sn.1/" + WWID_A, null, null, false));
        assertTrue(adaptor.commands.isEmpty());
    }

    // ----------------------------------------------------------------- (f) absent device

    @Test
    public void disconnectOfAnAbsentDeviceSucceedsWithoutTouchingTheHost() {
        TestAdaptor adaptor = adaptor(3);

        assertTrue(adaptor.disconnectPhysicalDisk(volumePath(WWID_A), null));
        assertTrue(adaptor.commands.isEmpty());
    }

    @Test
    public void disconnectByVolumeMapUsesTheVolumePath() throws IOException {
        Map<String, String> toDisconnect = new HashMap<>();
        toDisconnect.put(DiskTO.IQN, volumePath(WWID_A));

        assertTrue(adaptor(3).disconnectPhysicalDisk(toDisconnect));
    }

    // ----------------------------------------------------------------- (d) sibling-LUN-safe teardown

    @Test
    public void multipathTeardownRemovesOnlyTargetLunSlaves() throws IOException {
        addFcScsiDisk("sdb", "host3");
        addFcScsiDisk("sdc", "host3");
        addFcScsiDisk("sdd", "host3");
        addMultipathMap("dm-3", "map-a", WWID_A, "sdb", "sdc");
        addMultipathMap("dm-4", "map-b", WWID_B, "sdd");
        TestAdaptor adaptor = adaptor(3);

        assertTrue(adaptor.disconnectPhysicalDisk(volumePath(WWID_A), null));

        assertTrue(adaptor.commands.contains(List.of("multipath", "-f", "map-a")));
        assertEquals("1", read(devices.resolve("host3").resolve("target" + "sdb" + ":0:0").resolve("sdb:0:0:1").resolve("delete")));
        assertEquals("1", read(devices.resolve("host3").resolve("targetsdc:0:0").resolve("sdc:0:0:1").resolve("delete")));
        assertEquals("0", read(devices.resolve("host3").resolve("targetsdd:0:0").resolve("sdd:0:0:1").resolve("delete")));
    }

    // ----------------------------------------------------------------- (e) failed multipath flush

    @Test
    public void failedMultipathFlushLeavesSlavesIntact() throws IOException {
        addFcScsiDisk("sdb", "host3");
        addFcScsiDisk("sdc", "host3");
        addMultipathMap("dm-3", "map-a", WWID_A, "sdb", "sdc");
        TestAdaptor adaptor = adaptor(3);
        adaptor.commandResults.put("multipath -f map-a", "map in use");

        assertFalse(adaptor.disconnectPhysicalDisk(volumePath(WWID_A), null));

        assertEquals("0", read(devices.resolve("host3").resolve("targetsdb:0:0").resolve("sdb:0:0:1").resolve("delete")));
        assertEquals("0", read(devices.resolve("host3").resolve("targetsdc:0:0").resolve("sdc:0:0:1").resolve("delete")));
    }

    @Test
    public void multipathMapWithAForeignWwidIsNotFlushed() throws IOException {
        addFcScsiDisk("sdb", "host3");
        addMultipathMap("dm-3", "map-a", WWID_B, "sdb");
        // The by-id name for WWID_A points at a map whose uuid is WWID_B: refuse to flush it.
        Files.delete(byId.resolve("wwn-0x" + WWID_B));
        Files.createSymbolicLink(byId.resolve("wwn-0x" + WWID_A), devRoot.resolve("dm-3"));
        TestAdaptor adaptor = adaptor(3);

        assertFalse(adaptor.disconnectPhysicalDisk(volumePath(WWID_A), null));
        assertTrue(adaptor.commands.isEmpty());
    }

    // ----------------------------------------------------------------- plain FC path

    @Test
    public void plainFcPathRemovesOnlyItsOwnScsiDevice() throws IOException {
        addFcScsiDisk("sdb", "host3");
        addFcScsiDisk("sdc", "host3");
        addPlainByIdLink(WWID_A, "sdb");
        TestAdaptor adaptor = adaptor(3);

        assertTrue(adaptor.disconnectPhysicalDisk(volumePath(WWID_A), null));

        assertEquals("1", read(devices.resolve("host3").resolve("targetsdb:0:0").resolve("sdb:0:0:1").resolve("delete")));
        assertEquals("0", read(devices.resolve("host3").resolve("targetsdc:0:0").resolve("sdc:0:0:1").resolve("delete")));
        assertTrue(adaptor.commands.stream().noneMatch(c -> c.contains("-f")));
    }

    // ----------------------------------------------------------------- (c)/(h) claim by path

    @Test
    public void disconnectByPathClaimsOnlyFcBackedNetAppDevices() throws IOException {
        // An iSCSI-backed device: its SCSI host is not an fc_host, so the FC adaptor must not claim it.
        addScsiDisk("sdi", "host33");
        addPlainByIdLink(WWID_A, "sdi");
        TestAdaptor adaptor = adaptor(3);
        String localPath = byId + "/wwn-0x" + WWID_A;

        assertFalse(adaptor.disconnectPhysicalDiskByPath(localPath));
        assertEquals("0", read(devices.resolve("host33").resolve("targetsdi:0:0").resolve("sdi:0:0:1").resolve("delete")));
        assertFalse(adaptor.disconnectPhysicalDiskByPath("/dev/mapper/3" + WWID_A));
    }

    @Test
    public void disconnectByPathTreatsAnAbsentFcDeviceAsReleased() {
        assertTrue(adaptor(3).disconnectPhysicalDiskByPath(byId + "/wwn-0x" + WWID_A));
    }

    @Test
    public void disconnectByPathReleasesFcBackedDevice() throws IOException {
        addFcScsiDisk("sdb", "host3");
        addPlainByIdLink(WWID_A, "sdb");
        TestAdaptor adaptor = adaptor(3);

        assertTrue(adaptor.disconnectPhysicalDiskByPath(byId + "/wwn-0x" + WWID_A));
        assertEquals("1", read(devices.resolve("host3").resolve("targetsdb:0:0").resolve("sdb:0:0:1").resolve("delete")));
    }

    // ----------------------------------------------------------------- test seam

    /** Records external commands and lets tests control device presence and command outcomes. */
    static class TestAdaptor extends OntapFcStorageAdaptor {
        final List<List<String>> commands = new ArrayList<>();
        final Map<String, String> commandResults = new HashMap<>();
        long size;
        int sizeChecks;

        TestAdaptor(Path fcHostRoot, Path scsiHostRoot, Path sysBlock, Path byId, int waitTries, long waitIntervalMs) {
            super(fcHostRoot, scsiHostRoot, sysBlock, byId, waitTries, waitIntervalMs);
        }

        @Override
        protected String runCommand(String... command) {
            List<String> recorded = Collections.unmodifiableList(List.of(command));
            commands.add(recorded);
            return commandResults.get(String.join(" ", command));
        }

        @Override
        protected long getDeviceSize(String devicePath) {
            sizeChecks++;
            return size;
        }
    }
}
