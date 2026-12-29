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

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import com.ceph.rbd.Rbd;
import com.ceph.rbd.RbdException;
import com.ceph.rbd.RbdImage;

public class CephUtilTest {

    @Test
    public void testRemoveImageRetriesUntilTheWatchIsGone() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("busy", -16)).doThrow(new RbdException("busy", -16)).doNothing().when(rbd).remove("img");

        Assert.assertTrue(CephUtil.removeImage(rbd, "img", 5, 0));

        Mockito.verify(rbd, Mockito.times(3)).remove("img");
    }

    @Test
    public void testRemoveImageGivesUpAfterTheLastAttempt() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("busy", -16)).when(rbd).remove("img");

        Assert.assertThrows(RbdException.class, () -> CephUtil.removeImage(rbd, "img", 3, 0));

        Mockito.verify(rbd, Mockito.times(3)).remove("img");
    }

    @Test
    public void testRemoveImageDoesNotRetryOtherErrors() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("denied", -13)).when(rbd).remove("img");

        Assert.assertThrows(RbdException.class, () -> CephUtil.removeImage(rbd, "img", 3, 0));

        Mockito.verify(rbd, Mockito.times(1)).remove("img");
    }

    @Test
    public void testRemoveImageReportsAnImageThatIsAlreadyGone() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("no such image", -2)).when(rbd).remove("img");

        Assert.assertFalse(CephUtil.removeImage(rbd, "img", 3, 0));

        Mockito.verify(rbd, Mockito.times(1)).remove("img");
    }

    @Test
    public void testWithImageClosesTheImageAndReturnsTheResult() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        RbdImage image = Mockito.mock(RbdImage.class);
        Mockito.when(rbd.openReadOnly("img")).thenReturn(image);

        Assert.assertEquals("done", CephUtil.withImage(rbd, "img", true, i -> "done"));

        Mockito.verify(rbd).close(image);
        Mockito.verify(rbd, Mockito.never()).open("img");
    }

    @Test
    public void testWithImageClosesTheImageWhenTheFunctionFails() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        RbdImage image = Mockito.mock(RbdImage.class);
        Mockito.when(rbd.open("img")).thenReturn(image);

        Assert.assertThrows(RbdException.class, () -> CephUtil.withImage(rbd, "img", false, i -> {
            throw new RbdException("failed", -5);
        }));

        Mockito.verify(rbd).close(image);
    }

    @Test
    public void testWithImageKeepsTheResultWhenClosingFails() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        RbdImage image = Mockito.mock(RbdImage.class);
        Mockito.when(rbd.open("img")).thenReturn(image);
        Mockito.doThrow(new RbdException("close failed", -5)).when(rbd).close(image);

        Assert.assertEquals(42, (int) CephUtil.withImage(rbd, "img", false, i -> 42));
    }
}
