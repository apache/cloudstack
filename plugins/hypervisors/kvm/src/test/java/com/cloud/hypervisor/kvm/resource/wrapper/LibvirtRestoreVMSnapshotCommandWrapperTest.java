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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.RestoreVMSnapshotCommand;
import com.cloud.agent.api.VMSnapshotTO;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtRestoreVMSnapshotCommandWrapperTest {

    private static final String VM_NAME = "i-2-10-VM";
    private static final String DOMAIN_XML = "<domain><devices><graphics type='vnc' passwd='VncS3cr3t'/></devices></domain>";
    private static final String SNAPSHOT_XML = "<domainsnapshot><name>snap</name>" + DOMAIN_XML + "</domainsnapshot>";

    @Mock
    private LibvirtComputingResource libvirtComputingResource;
    @Mock
    private LibvirtUtilitiesHelper libvirtUtilitiesHelper;
    @Mock
    private Connect connect;
    @Mock
    private Domain domain;
    @Mock
    private RestoreVMSnapshotCommand command;
    @Mock
    private VMSnapshotTO snapshot;

    private final LibvirtRestoreVMSnapshotCommandWrapper wrapper = new LibvirtRestoreVMSnapshotCommandWrapper();

    @Before
    public void setUp() throws LibvirtException {
        Mockito.when(command.getVmName()).thenReturn(VM_NAME);
        Mockito.when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        Mockito.when(libvirtUtilitiesHelper.getConnection()).thenReturn(connect);
    }

    @Test
    public void executeRedefinesSnapshotsWithSecureDomainXml() throws LibvirtException {
        Mockito.when(libvirtComputingResource.getDomain(connect, VM_NAME)).thenReturn(domain);
        Mockito.when(domain.getXMLDesc(LibvirtRestoreVMSnapshotCommandWrapper.VIR_DOMAIN_XML_SECURE)).thenReturn(DOMAIN_XML);
        Mockito.when(command.getSnapshots()).thenReturn(Collections.singletonList(snapshot));
        Mockito.when(command.getSnapshotAndParents()).thenReturn(Collections.emptyMap());
        Mockito.when(snapshot.getId()).thenReturn(1L);
        Mockito.when(snapshot.getCurrent()).thenReturn(true);
        Mockito.when(libvirtUtilitiesHelper.generateVMSnapshotXML(snapshot, null, DOMAIN_XML)).thenReturn(SNAPSHOT_XML);

        Answer answer = wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        Mockito.verify(domain).getXMLDesc(1);
        Mockito.verify(domain).snapshotCreateXML(SNAPSHOT_XML, 3);
        Mockito.verify(domain).free();
    }

    @Test
    public void executeFailsWhenDomainIsNotFound() throws LibvirtException {
        Mockito.when(libvirtComputingResource.getDomain(connect, VM_NAME)).thenReturn(null);

        Answer answer = wrapper.execute(command, libvirtComputingResource);

        assertFalse(answer.getResult());
        assertTrue(answer.getDetails().contains(VM_NAME));
    }
}
