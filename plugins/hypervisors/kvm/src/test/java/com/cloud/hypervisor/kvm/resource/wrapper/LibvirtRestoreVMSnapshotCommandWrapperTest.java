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
package com.cloud.hypervisor.kvm.resource.wrapper;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.RestoreVMSnapshotAnswer;
import com.cloud.agent.api.RestoreVMSnapshotCommand;
import com.cloud.agent.api.VMSnapshotTO;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.vm.snapshot.VMSnapshot;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtRestoreVMSnapshotCommandWrapperTest {

    private static final String VM_NAME = "i-2-79-VM";
    private static final String SNAPSHOT_XML = "<domainsnapshot/>";

    @Mock
    private LibvirtComputingResource libvirtComputingResource;
    @Mock
    private LibvirtUtilitiesHelper libvirtUtilitiesHelper;
    @Mock
    private Connect conn;
    @Mock
    private Domain domain;

    private final LibvirtRestoreVMSnapshotCommandWrapper wrapper = new LibvirtRestoreVMSnapshotCommandWrapper();

    @Before
    public void setUp() throws LibvirtException {
        when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        when(libvirtUtilitiesHelper.getConnection()).thenReturn(conn);
        when(libvirtComputingResource.getDomain(conn, VM_NAME)).thenReturn(domain);
        when(domain.getXMLDesc(0)).thenReturn("<domain/>");
    }

    private VMSnapshotTO snapshot(long id, Boolean current) {
        return new VMSnapshotTO(id, VM_NAME + "_VS_" + id, VMSnapshot.Type.DiskAndMemory, 0L, null, current, null, true);
    }

    private RestoreVMSnapshotCommand command(VMSnapshotTO... snapshots) {
        RestoreVMSnapshotCommand command = new RestoreVMSnapshotCommand(VM_NAME, null, new ArrayList<>(), "Other (64-bit)");
        command.setSnapshots(Arrays.asList(snapshots));
        Map<Long, VMSnapshotTO> snapshotAndParents = new HashMap<>();
        for (VMSnapshotTO snapshot : snapshots) {
            snapshotAndParents.put(snapshot.getId(), null);
        }
        command.setSnapshotAndParents(snapshotAndParents);
        return command;
    }

    @Test
    public void testExecuteRedefinesCurrentSnapshotAsCurrent() throws LibvirtException {
        when(libvirtUtilitiesHelper.generateVMSnapshotXML(any(), any(), anyString())).thenReturn(SNAPSHOT_XML);

        Answer answer = wrapper.execute(command(snapshot(2L, true)), libvirtComputingResource);

        assertTrue(answer instanceof RestoreVMSnapshotAnswer);
        assertTrue(answer.getResult());
        verify(domain).snapshotCreateXML(SNAPSHOT_XML, 3); // REDEFINE | CURRENT
    }

    @Test
    public void testExecuteRedefinesOtherSnapshotWithoutCurrentFlag() throws LibvirtException {
        when(libvirtUtilitiesHelper.generateVMSnapshotXML(any(), any(), anyString())).thenReturn(SNAPSHOT_XML);

        Answer answer = wrapper.execute(command(snapshot(3L, false)), libvirtComputingResource);

        assertTrue(answer.getResult());
        verify(domain).snapshotCreateXML(SNAPSHOT_XML, 1); // REDEFINE
    }

    @Test
    public void testExecuteSkipsSnapshotThatWasNeverCreated() throws LibvirtException {
        // An older management server also sends snapshots whose creation failed; they have no "current" flag
        // and are not in the disk image (apache/cloudstack#12998). This used to throw a NullPointerException.
        Answer answer = wrapper.execute(command(snapshot(1L, null)), libvirtComputingResource);

        assertTrue(answer instanceof RestoreVMSnapshotAnswer);
        assertTrue(answer.getResult());
        verify(domain, never()).snapshotCreateXML(anyString(), anyInt());
    }

    @Test
    public void testExecuteStillRedefinesCreatedSnapshotsAfterOneThatWasNeverCreated() throws LibvirtException {
        when(libvirtUtilitiesHelper.generateVMSnapshotXML(any(), any(), anyString())).thenReturn(SNAPSHOT_XML);

        Answer answer = wrapper.execute(command(snapshot(1L, null), snapshot(2L, true)), libvirtComputingResource);

        assertTrue(answer.getResult());
        verify(domain).snapshotCreateXML(SNAPSHOT_XML, 3);
    }
}
