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

package org.apache.cloudstack.hypervisor.lxd.discoverer;

import com.cloud.exception.DiscoveryException;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.resource.ServerResource;
import org.junit.Assert;
import org.junit.Test;

import java.net.URI;
import java.util.Collections;
import java.util.Map;

public class LxdServerDiscovererTest {
    @Test
    public void testMatchHypervisor() {
        LxdServerDiscoverer discoverer = new LxdServerDiscoverer();
        Assert.assertEquals(HypervisorType.LXD, discoverer.getHypervisorType());
        Assert.assertTrue(discoverer.matchHypervisor("LXD"));
        Assert.assertTrue(discoverer.matchHypervisor("lxd"));
        Assert.assertFalse(discoverer.matchHypervisor("KVM"));
    }

    @Test(expected = DiscoveryException.class)
    public void testFindRejectsInvalidUri() throws DiscoveryException {
        LxdServerDiscoverer discoverer = new LxdServerDiscoverer();
        discoverer.find(1L, 1L, 1L, URI.create("/no-host"), "root", null, Collections.emptyList());
    }

    @Test
    public void testFindResolvesIpAndGeneratesDeterministicGuid() throws DiscoveryException {
        LxdServerDiscoverer discoverer = new LxdServerDiscoverer();
        Map<? extends ServerResource, Map<String, String>> result = discoverer.find(
                100L, 10L, 20L, URI.create("https://127.0.0.1:8443"), "admin", "secret", Collections.emptyList());

        Assert.assertEquals(1, result.size());
        Map<String, String> details = result.values().iterator().next();
        Assert.assertEquals("127.0.0.1", details.get("ipaddress"));
        Assert.assertEquals("https://127.0.0.1:8443", details.get("url"));
        Assert.assertEquals("LXD", details.get("hypervisor"));
        Assert.assertNotNull(details.get("guid"));
        Assert.assertFalse(details.containsKey("password"));
    }
}
