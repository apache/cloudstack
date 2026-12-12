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

package org.apache.cloudstack.hypervisor.lxd.storage;

import org.junit.Assert;
import org.junit.Test;

public class LxdStorageAdaptorTest {
    @Test
    public void testValidationAndFailurePropagation() {
        LxdStorageAdaptor adaptor = new LxdStorageAdaptor("zfs-pool", "zfs") {
            @Override
            protected boolean executeStorageCli(String... args) {
                return false;
            }
        };

        Assert.assertEquals("zfs-pool", adaptor.getPoolName());
        Assert.assertEquals("zfs", adaptor.getPoolType());
        Assert.assertFalse(adaptor.createVolume("", 1024));
        Assert.assertFalse(adaptor.createVolume("vol-1", 1024));
        Assert.assertFalse(adaptor.deleteVolume("vol-1"));
        Assert.assertFalse(adaptor.resizeVolume("vol-1", 0));
        Assert.assertFalse(adaptor.cloneVolume("vol-1", "vol-2"));
        Assert.assertFalse(adaptor.createSnapshot("vol-1", "snap-1"));
        Assert.assertFalse(adaptor.deleteSnapshot("vol-1", "snap-1"));
        Assert.assertFalse(adaptor.restoreSnapshot("vol-1", "snap-1"));
    }
}

