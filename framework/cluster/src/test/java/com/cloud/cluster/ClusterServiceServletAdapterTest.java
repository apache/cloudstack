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
package com.cloud.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.Properties;

import javax.naming.ConfigurationException;

import org.apache.cloudstack.framework.config.ConfigDepot;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.utils.component.ComponentLifecycle;
import com.cloud.utils.db.DbProperties;

@RunWith(MockitoJUnitRunner.class)
public class ClusterServiceServletAdapterTest {

    @Mock
    private ClusterManager _manager;
    @Mock
    private ManagementServerHostDao _mshostDao;
    @Mock
    protected ConfigDepot _configDepot;

    @InjectMocks
    ClusterServiceServletAdapter clusterServiceServletAdapter;
    ClusterManagerImpl clusterManagerImpl;

    @Before
    public void setup() throws IllegalArgumentException, IllegalAccessException, NoSuchFieldException, SecurityException {
        clusterManagerImpl = new ClusterManagerImpl();
    }

    @Test
    public void testRunLevel() {
        int runLevel = clusterServiceServletAdapter.getRunLevel();
        assertTrue(runLevel == ComponentLifecycle.RUN_LEVEL_COMPONENT);
        assertTrue(runLevel == clusterManagerImpl.getRunLevel());
    }

    private void configureWithServletPort(String port) throws ConfigurationException {
        Properties dbProperties = new Properties();
        if (port != null) {
            dbProperties.setProperty("cluster.servlet.port", port);
        }
        try (MockedStatic<DbProperties> dbPropertiesMock = Mockito.mockStatic(DbProperties.class)) {
            dbPropertiesMock.when(DbProperties::getDbProperties).thenReturn(dbProperties);
            assertTrue(clusterServiceServletAdapter.configure("ClusterServiceServletAdapter", Collections.emptyMap()));
        }
    }

    @Test
    public void configureUsesServletPortFromDbProperties() throws ConfigurationException {
        configureWithServletPort("19090");
        assertEquals(19090, clusterServiceServletAdapter.getServicePort());
    }

    @Test
    public void configureUsesDefaultPortWhenPropertyIsMissing() throws ConfigurationException {
        configureWithServletPort(null);
        assertEquals(9090, clusterServiceServletAdapter.getServicePort());
    }

    @Test
    public void getServiceEndpointNameUsesPortOfPeer() {
        ManagementServerHostVO peer = Mockito.mock(ManagementServerHostVO.class);
        Mockito.when(peer.getServiceIP()).thenReturn("192.0.2.10");
        Mockito.when(peer.getServicePort()).thenReturn(19090);
        Mockito.when(_mshostDao.findByMsid(1L)).thenReturn(peer);
        assertEquals("https://192.0.2.10:19090/clusterservice", clusterServiceServletAdapter.getServiceEndpointName("1"));
    }
}
