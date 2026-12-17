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
package com.cloud.agent.api;

import org.junit.Assert;
import org.junit.Test;

public class HostStatsEntryBaseTest {

    @Test
    public void constructorKeepsEveryValue() {
        HostStatsEntryBase stats = new HostStatsEntryBase(5L, "host", 10.0, 2.0, 20.0, 30.0, 1000.0, 400.0);

        Assert.assertEquals(5L, stats.getHostId());
        Assert.assertEquals("host", stats.getEntityType());
        Assert.assertEquals(10.0, stats.getCpuUtilization(), 0);
        Assert.assertEquals(2.0, stats.getLoadAverage(), 0);
        Assert.assertEquals(20.0, stats.getNetworkReadKBs(), 0);
        Assert.assertEquals(30.0, stats.getNetworkWriteKBs(), 0);
        Assert.assertEquals(1000.0, stats.getTotalMemoryKBs(), 0);
        Assert.assertEquals(400.0, stats.getFreeMemoryKBs(), 0);
        Assert.assertSame(stats, stats.getHostStats());
    }

    @Test
    public void settersUpdateTheValues() {
        HostStatsEntryBase stats = new HostStatsEntryBase();
        stats.setHostId(7L);
        stats.setEntityType("host");
        stats.setCpuUtilization(55.5);
        stats.setAverageLoad(1.5);
        stats.setNetworkReadKBs(11.0);
        stats.setNetworkWriteKBs(12.0);
        stats.setTotalMemoryKBs(2048.0);
        stats.setFreeMemoryKBs(1024.0);

        Assert.assertEquals(7L, stats.getHostId());
        Assert.assertEquals("host", stats.getEntityType());
        Assert.assertEquals(55.5, stats.getCpuUtilization(), 0);
        Assert.assertEquals(1.5, stats.getLoadAverage(), 0);
        Assert.assertEquals(11.0, stats.getNetworkReadKBs(), 0);
        Assert.assertEquals(12.0, stats.getNetworkWriteKBs(), 0);
        Assert.assertEquals(2048.0, stats.getTotalMemoryKBs(), 0);
        Assert.assertEquals(1024.0, stats.getFreeMemoryKBs(), 0);
    }

    @Test
    public void usedMemoryIsTotalMinusFreeInBytes() {
        HostStatsEntryBase stats = new HostStatsEntryBase(5L, "host", 0, 0, 0, 0, 1000.0, 400.0);

        Assert.assertEquals(600.0 * 1024, stats.getUsedMemory(), 0);
    }
}
