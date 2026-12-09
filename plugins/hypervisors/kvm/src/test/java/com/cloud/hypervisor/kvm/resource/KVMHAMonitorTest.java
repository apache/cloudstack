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
package com.cloud.hypervisor.kvm.resource;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.hypervisor.kvm.resource.KVMHABase.HAStoragePool;
import com.cloud.hypervisor.kvm.resource.KVMHABase.PoolType;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;

@RunWith(MockitoJUnitRunner.class)
public class KVMHAMonitorTest {

    private static final long SHORT_INTERVAL_MS = 300;

    private KVMHAMonitor monitor;

    @Before
    public void setUp() {
        monitor = new KVMHAMonitor("10.0.0.2");
    }

    private HAStoragePool mockPool(String uuid) {
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        Mockito.when(pool.getUuid()).thenReturn(uuid);
        Mockito.when(pool.getLocalPath()).thenReturn("/mnt/" + uuid);
        return new HAStoragePool(pool, "10.0.0.10", "/export/primary", PoolType.PrimaryStorage);
    }

    private long timeWaitForNextHeartBeat() {
        long start = System.currentTimeMillis();
        monitor.waitForNextHeartBeat();
        return System.currentTimeMillis() - start;
    }

    @Test
    public void waitForNextHeartBeatWaitsTheFullIntervalWithoutRequest() {
        monitor._heartBeatUpdateFreqInMs = SHORT_INTERVAL_MS;

        Assert.assertTrue(timeWaitForNextHeartBeat() >= SHORT_INTERVAL_MS);
    }

    @Test
    public void addingANewPoolTriggersAnImmediateHeartBeat() {
        monitor._heartBeatUpdateFreqInMs = 60000;

        monitor.addStoragePool(mockPool("pool-1"));

        Assert.assertTrue(timeWaitForNextHeartBeat() < 5000);
        Assert.assertNotNull(monitor.getStoragePool("pool-1"));
    }

    @Test
    public void addingAnAlreadyMonitoredPoolDoesNotTriggerAHeartBeat() {
        monitor._heartBeatUpdateFreqInMs = SHORT_INTERVAL_MS;
        monitor.addStoragePool(mockPool("pool-1"));
        monitor.waitForNextHeartBeat();

        monitor.addStoragePool(mockPool("pool-1"));

        Assert.assertTrue(timeWaitForNextHeartBeat() >= SHORT_INTERVAL_MS);
    }

    @Test
    public void requestedHeartBeatIsConsumedOnce() {
        monitor._heartBeatUpdateFreqInMs = SHORT_INTERVAL_MS;
        monitor.requestHeartBeat();
        monitor.waitForNextHeartBeat();

        Assert.assertTrue(timeWaitForNextHeartBeat() >= SHORT_INTERVAL_MS);
    }
}
