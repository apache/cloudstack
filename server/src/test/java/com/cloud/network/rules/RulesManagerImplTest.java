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
package com.cloud.network.rules;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.network.NetworkModel;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.LoadBalancerVMMapDao;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.vm.Nic;
import com.cloud.vm.dao.NicNetworkMapDao;
import com.cloud.vm.dao.NicSecondaryIpDao;
import com.cloud.vm.dao.NicSecondaryIpVO;

@RunWith(MockitoJUnitRunner.Silent.class)
public class RulesManagerImplTest {

    @Mock
    PortForwardingRulesDao _portForwardingDao;
    @Mock
    FirewallRulesDao _firewallDao;
    @Mock
    IPAddressDao _ipAddressDao;
    @Mock
    LoadBalancerVMMapDao _loadBalancerVMMapDao;
    @Mock
    NicNetworkMapDao _nicNetworkMapDao;
    @Mock
    NicSecondaryIpDao _nicSecondaryDao;
    @Mock
    NetworkModel _networkModel;

    @InjectMocks
    RulesManagerImpl rulesManager = new RulesManagerImpl();

    private Nic nic;

    @Before
    public void setUp() {
        nic = mock(Nic.class);
        when(nic.getId()).thenReturn(11L);
        when(nic.getInstanceId()).thenReturn(5L);
        when(nic.getNetworkId()).thenReturn(205L);
        when(nic.getIPv4Address()).thenReturn("10.2.0.10");
    }

    private void mockSecondaryIp(long networkId, String ip4Address) {
        NicSecondaryIpVO secondaryIp = mock(NicSecondaryIpVO.class);
        when(secondaryIp.getNetworkId()).thenReturn(networkId);
        when(secondaryIp.getIp4Address()).thenReturn(ip4Address);
        when(_nicSecondaryDao.listByNicId(11L)).thenReturn(Collections.singletonList(secondaryIp));
    }

    @Test
    public void listAssociatedRulesForGuestNicFindsRuleOnSecondaryIpOfAnotherNetwork() {
        mockSecondaryIp(206L, "10.1.0.50");
        PortForwardingRuleVO rule = mock(PortForwardingRuleVO.class);
        when(_portForwardingDao.listByNetworkAndDestIpAddr("10.1.0.50", 206L)).thenReturn(Collections.singletonList(rule));

        List<FirewallRuleVO> result = rulesManager.listAssociatedRulesForGuestNic(nic);

        Assert.assertEquals(Collections.singletonList(rule), result);
    }

    @Test
    public void listAssociatedRulesForGuestNicSkipsSecondaryIpWithoutIpv4() {
        mockSecondaryIp(206L, null);

        Assert.assertTrue(rulesManager.listAssociatedRulesForGuestNic(nic).isEmpty());
        verify(_portForwardingDao, never()).listByNetworkAndDestIpAddr(null, 206L);
    }
}
