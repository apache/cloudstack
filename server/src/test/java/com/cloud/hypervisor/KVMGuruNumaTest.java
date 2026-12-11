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
package com.cloud.hypervisor;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.utils.numa.NumaSettings;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.service.dao.ServiceOfferingDetailsDao;
import com.cloud.template.VirtualMachineTemplate.BootloaderType;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;

@RunWith(MockitoJUnitRunner.class)
public class KVMGuruNumaTest {

    private static final long OFFERING_ID = 11L;

    @Mock
    private ServiceOfferingDetailsDao serviceOfferingDetailsDaoMock;
    @Mock
    private VirtualMachineProfile vmProfileMock;

    @InjectMocks
    private KVMGuru guru = new KVMGuru();

    private VirtualMachineTO to;

    @Before
    public void setUp() {
        to = new VirtualMachineTO(1L, "i-2-3-VM", VirtualMachine.Type.User, 8, 1000, 2000, 1024L, 2048L, BootloaderType.HVM, "Other", false, false, "password");
        Mockito.when(vmProfileMock.getServiceOfferingId()).thenReturn(OFFERING_ID);
    }

    private void offeringHas(Map<String, String> details) {
        Mockito.when(serviceOfferingDetailsDaoMock.listDetailsKeyPairs(OFFERING_ID, NumaSettings.KEYS)).thenReturn(details);
    }

    @Test
    public void theNumaSettingsOfTheOfferingReachTheVmDetails() {
        Map<String, String> offeringDetails = new HashMap<>();
        offeringDetails.put(NumaSettings.POLICY, "strict");
        offeringDetails.put(NumaSettings.NODES, "2");
        offeringHas(offeringDetails);
        to.setDetails(Collections.singletonMap("rootDiskController", "scsi"));

        guru.applyNumaSettingsOfServiceOffering(to, vmProfileMock);

        Assert.assertEquals("strict", to.getDetails().get(NumaSettings.POLICY));
        Assert.assertEquals("2", to.getDetails().get(NumaSettings.NODES));
        Assert.assertFalse(to.getDetails().containsKey(NumaSettings.PIN));
        Assert.assertEquals("scsi", to.getDetails().get("rootDiskController"));
    }

    @Test
    public void theNumaSettingsOfTheOfferingReachAVmWithoutDetails() {
        offeringHas(Collections.singletonMap(NumaSettings.POLICY, "preferred"));

        guru.applyNumaSettingsOfServiceOffering(to, vmProfileMock);

        Assert.assertEquals("preferred", to.getDetails().get(NumaSettings.POLICY));
    }

    @Test
    public void numaSettingsSetAsVmDetailsAreLeftOut() {
        offeringHas(new HashMap<>());
        Map<String, String> vmDetails = new HashMap<>();
        vmDetails.put(NumaSettings.POLICY, "strict");
        vmDetails.put(NumaSettings.PIN, "node");
        vmDetails.put("rootDiskController", "scsi");
        to.setDetails(vmDetails);

        guru.applyNumaSettingsOfServiceOffering(to, vmProfileMock);

        Assert.assertFalse(to.getDetails().containsKey(NumaSettings.POLICY));
        Assert.assertFalse(to.getDetails().containsKey(NumaSettings.PIN));
        Assert.assertEquals("scsi", to.getDetails().get("rootDiskController"));
    }

    @Test
    public void theOfferingWinsOverTheSameKeysInTheVmDetails() {
        offeringHas(Collections.singletonMap(NumaSettings.POLICY, "preferred"));
        Map<String, String> vmDetails = new HashMap<>();
        vmDetails.put(NumaSettings.POLICY, "strict");
        vmDetails.put(NumaSettings.NODES, "4");
        to.setDetails(vmDetails);

        guru.applyNumaSettingsOfServiceOffering(to, vmProfileMock);

        Assert.assertEquals("preferred", to.getDetails().get(NumaSettings.POLICY));
        Assert.assertFalse(to.getDetails().containsKey(NumaSettings.NODES));
    }

    @Test
    public void aVmWithoutNumaSettingsKeepsItsDetailsUntouched() {
        offeringHas(null);
        Map<String, String> vmDetails = Collections.singletonMap("rootDiskController", "scsi");
        to.setDetails(vmDetails);

        guru.applyNumaSettingsOfServiceOffering(to, vmProfileMock);

        Assert.assertSame(vmDetails, to.getDetails());
    }
}
