//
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
//

package com.cloud.hypervisor.kvm.resource;

import com.cloud.utils.exception.CloudRuntimeException;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.TypedIntParameter;
import org.libvirt.TypedParameter;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class MigrateKVMAsyncTest {

    @Mock
    private LibvirtComputingResource libvirtComputingResource;
    @Mock
    private Connect connect;
    @Mock
    private Domain domain;


    @Test
    public void createTypedParameterListTestNoMigrateDiskLabels() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "testxml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, null);

        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();

        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);

        Assert.assertEquals(4, result.length);

        Assert.assertEquals("tst", result[0].getValueAsString());
        Assert.assertEquals("testxml", result[1].getValueAsString());
        Assert.assertEquals("tcp:1.1.1.1", result[2].getValueAsString());
        Assert.assertEquals("10", result[3].getValueAsString());

    }

    @Test
    public void createTypedParameterListTestWithMigrateDiskLabels() {
        Set<String> labels = Set.of("vda", "vdb");
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "testxml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, labels);

        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();

        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);

        Assert.assertEquals(6, result.length);

        Assert.assertEquals("tst", result[0].getValueAsString());
        Assert.assertEquals("testxml", result[1].getValueAsString());
        Assert.assertEquals("tcp:1.1.1.1", result[2].getValueAsString());
        Assert.assertEquals("10", result[3].getValueAsString());

        Assert.assertEquals(labels, Set.of(result[4].getValueAsString(), result[5].getValueAsString()));
    }

    @Test
    public void buildMigrateFlagsSetsTlsWhenEncryptionEnabled() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, true, false, false, "", 0, "tst", "1.1.1.1", null, null);
        long flags = migrateKVMAsync.buildMigrateFlags(9000000L);
        Assert.assertTrue("VIR_MIGRATE_TLS must be set when encryption is enabled", (flags & 65536L) != 0L);
    }

    @Test(expected = CloudRuntimeException.class)
    public void buildMigrateFlagsFailsClosedWhenEncryptionRequiredButLibvirtTooOld() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, true, false, false, "", 0, "tst", "1.1.1.1", null, null);
        migrateKVMAsync.buildMigrateFlags(3000000L);
    }

    @Test
    public void buildMigrateFlagsOmitsTlsWhenEncryptionDisabled() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, null);
        long flags = migrateKVMAsync.buildMigrateFlags(9000000L);
        Assert.assertEquals("VIR_MIGRATE_TLS must NOT be set when encryption is disabled", 0L, (flags & 65536L));
    }

    @Test
    public void buildMigrateFlagsSetsParallelWhenEnabled() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, true, false, "", 0, "tst", "1.1.1.1", null, null);
        long flags = migrateKVMAsync.buildMigrateFlags(9000000L);
        Assert.assertTrue("VIR_MIGRATE_PARALLEL must be set when parallel migration is enabled", (flags & 131072L) != 0L);
        Assert.assertEquals("legacy VIR_MIGRATE_COMPRESSED must be OFF with multifd", 0L, (flags & 2048L));
    }

    @Test
    public void buildMigrateFlagsLegacyCompressionOnlyWhenNotParallel() {
        MigrateKVMAsync notParallel = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, null);
        Assert.assertTrue("compression on for non-parallel migration", (notParallel.buildMigrateFlags(9000000L) & 2048L) != 0L);
        MigrateKVMAsync parallel = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, true, false, "", 0, "tst", "1.1.1.1", null, null);
        Assert.assertEquals("compression off for multifd migration", 0L, (parallel.buildMigrateFlags(9000000L) & 2048L));
    }

    @Test
    public void buildMigrateFlagsSetsUnsafeWhenAllowed() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, true, "", 0, "tst", "1.1.1.1", null, null);
        long flags = migrateKVMAsync.buildMigrateFlags(9000000L);
        Assert.assertTrue("VIR_MIGRATE_UNSAFE must be set when migrate.allow.unsafe is on", (flags & 512L) != 0L);
    }

    @Test
    public void createTypedParameterListIncludesCompressionWhenMethodSet() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "xbzrle", 0, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("5 fixed params when a compression method is set", 5, result.length);
        Assert.assertEquals("xbzrle", result[4].getValueAsString());
    }

    @Test
    public void createTypedParameterListOmitsCompressionWhenMethodBlank() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("no compression param when method blank", 4, result.length);
    }

    @Test
    public void createTypedParameterListBindsListenAddressWhenDedicatedMigrationNetwork() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 0, "tst", "192.0.2.17", "192.0.2.17", null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("5 fixed params when a migration listen address is set", 5, result.length);
        Assert.assertEquals("tcp:192.0.2.17", result[2].getValueAsString());
        Assert.assertEquals("192.0.2.17", result[4].getValueAsString());
    }

    @Test
    public void createTypedParameterListOmitsListenAddressWhenBlank() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 0, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("no listen-address param when blank", 4, result.length);
    }

    @Test
    public void createTypedParameterListIncludesParallelConnectionsWhenParallelEnabled() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, true, false, "", 4, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("extra param for parallel connections", 5, result.length);
        Assert.assertEquals(4, ((TypedIntParameter) result[4]).value);
    }

    @Test
    public void createTypedParameterListOmitsParallelConnectionsWhenParallelDisabled() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "", 4, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(6000000L);
        Assert.assertEquals("no parallel-connections param when parallel disabled", 4, result.length);
    }

    @Test
    public void createTypedParameterListOmitsParallelConnectionsOnOldLibvirt() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, true, false, "", 4, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();
        TypedParameter[] result = migrateKVMAsync.createTypedParameterList(5001000L);
        Assert.assertEquals("no parallel-connections param on old libvirt", 4, result.length);
    }

    @Test
    public void buildMigrateFlagsSetsAutoConvergeAndParallelOnlyOnCapableLibvirt() {
        MigrateKVMAsync migrateKVMAsync = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, true, false, true, false, "", 0, "tst", "1.1.1.1", null, null);

        long capable = migrateKVMAsync.buildMigrateFlags(9000000L);
        long old = migrateKVMAsync.buildMigrateFlags(1000000L);

        Assert.assertTrue((capable & 8192L) != 0L);
        Assert.assertTrue((capable & 131072L) != 0L);
        Assert.assertEquals(0L, old & 8192L);
        Assert.assertEquals(0L, old & 131072L);
    }

    @Test
    public void createTypedParameterListOmitsTuningParamsTheMigrationCannotUse() {
        MigrateKVMAsync multifdWithoutChannelCount = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, true, false, "xbzrle", 0, "tst", "1.1.1.1", null, null);
        MigrateKVMAsync compressionOnOldLibvirt = new MigrateKVMAsync(libvirtComputingResource, domain, connect, "xml",
                false, false, false, false, false, false, "xbzrle", 0, "tst", "1.1.1.1", null, null);
        Mockito.doReturn(10).when(libvirtComputingResource).getMigrateSpeed();

        Assert.assertEquals(4, multifdWithoutChannelCount.createTypedParameterList(6000000L).length);
        Assert.assertEquals(4, compressionOnOldLibvirt.createTypedParameterList(1000000L).length);
    }
}
