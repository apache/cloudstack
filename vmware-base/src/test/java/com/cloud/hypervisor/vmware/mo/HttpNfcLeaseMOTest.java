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
package com.cloud.hypervisor.vmware.mo;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import com.cloud.hypervisor.vmware.util.VmwareContext;
import com.vmware.vim25.ManagedObjectReference;
import com.vmware.vim25.VimPortType;

public class HttpNfcLeaseMOTest {

    private HttpNfcLeaseMO lease(final VimPortType service) {
        final VmwareContext context = Mockito.mock(VmwareContext.class);
        Mockito.when(context.getService()).thenReturn(service);
        final ManagedObjectReference mor = new ManagedObjectReference();
        mor.setType("HttpNfcLease");
        mor.setValue("session[1]52");
        return new HttpNfcLeaseMO(context, mor);
    }

    @Test
    public void testAbortedLeaseIsAbortedOnceAndNeverCompletedOrProgressed() throws Exception {
        final VimPortType service = Mockito.mock(VimPortType.class);
        final HttpNfcLeaseMO lease = lease(service);
        Assert.assertFalse(lease.isAborted());

        lease.abortLease();
        // the import's own cleanup aborts again, and its completion path and progress reporter still run
        lease.abortLease();
        lease.updateLeaseProgress(100);
        lease.completeLease();

        Assert.assertTrue(lease.isAborted());
        Mockito.verify(service, Mockito.times(1)).httpNfcLeaseAbort(Mockito.any(), Mockito.any());
        Mockito.verify(service, Mockito.never()).httpNfcLeaseComplete(Mockito.any());
        Mockito.verify(service, Mockito.never()).httpNfcLeaseProgress(Mockito.any(), Mockito.anyInt());
    }

    @Test
    public void testFailedAbortLeavesTheLeaseInUse() throws Exception {
        final VimPortType service = Mockito.mock(VimPortType.class);
        Mockito.doThrow(new RuntimeException("vCenter did not answer")).when(service).httpNfcLeaseAbort(Mockito.any(), Mockito.any());
        final HttpNfcLeaseMO lease = lease(service);

        try {
            lease.abortLease();
            Assert.fail("The failed abort was not reported");
        } catch (RuntimeException expected) {
        }

        Assert.assertFalse(lease.isAborted());
        lease.updateLeaseProgress(50);
        lease.completeLease();

        Mockito.verify(service).httpNfcLeaseProgress(Mockito.any(), Mockito.eq(50));
        Mockito.verify(service).httpNfcLeaseComplete(Mockito.any());
    }

    @Test
    public void testLeaseThatWasNotAbortedCompletesAsBefore() throws Exception {
        final VimPortType service = Mockito.mock(VimPortType.class);
        final HttpNfcLeaseMO lease = lease(service);

        lease.updateLeaseProgress(50);
        lease.completeLease();

        Mockito.verify(service).httpNfcLeaseProgress(Mockito.any(), Mockito.eq(50));
        Mockito.verify(service).httpNfcLeaseComplete(Mockito.any());
        Mockito.verify(service, Mockito.never()).httpNfcLeaseAbort(Mockito.any(), Mockito.any());
    }
}
