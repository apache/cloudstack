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
package com.cloud.storage.dao;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Test;

import com.cloud.storage.GuestOSHypervisorVO;
import com.cloud.storage.GuestOSVO;

public class GuestOSMappingChainTest {

    private GuestOSDao guestOsDao;
    private Map<Long, GuestOSVO> guestOses;
    private Map<Long, GuestOSHypervisorVO> mappings;

    @Before
    public void setUp() {
        guestOsDao = mock(GuestOSDao.class);
        guestOses = new HashMap<>();
        mappings = new HashMap<>();
    }

    private GuestOSVO addGuestOs(long id, Long previousId) {
        GuestOSVO guestOs = mock(GuestOSVO.class);
        when(guestOs.getId()).thenReturn(id);
        when(guestOs.getPreviousGuestOsId()).thenReturn(previousId);
        guestOses.put(id, guestOs);
        when(guestOsDao.findByIdIncludingRemoved(id)).thenReturn(guestOs);
        return guestOs;
    }

    private void addMapping(long guestOsId, String name) {
        GuestOSHypervisorVO mapping = mock(GuestOSHypervisorVO.class);
        when(mapping.getGuestOsName()).thenReturn(name);
        mappings.put(guestOsId, mapping);
    }

    private List<GuestOSHypervisorVO> resolve(GuestOSVO guestOs) {
        return GuestOSMappingChain.resolve(guestOs, guestOsDao, os -> mappings.get(os.getId()));
    }

    private static List<String> names(List<GuestOSHypervisorVO> list) {
        return list.stream().map(GuestOSHypervisorVO::getGuestOsName).collect(Collectors.toList());
    }

    @Test
    public void testNoMappingReturnsEmpty() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 24L);
        addGuestOs(24L, null);
        assertTrue(resolve(ubuntu2604).isEmpty());
    }

    @Test
    public void testCurrentGuestOsSupportedHasNoFallback() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 24L);
        addGuestOs(24L, null);
        addMapping(26L, "ubuntu2604");
        addMapping(24L, "ubuntu2404");
        // the full supported chain is returned; the first entry is the one to use
        assertEquals(Arrays.asList("ubuntu2604", "ubuntu2404"), names(resolve(ubuntu2604)));
    }

    @Test
    public void testUnsupportedCurrentFallsBackToPrevious() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 24L);
        addGuestOs(24L, null);
        addMapping(24L, "ubuntu2404");
        assertEquals(Arrays.asList("ubuntu2404"), names(resolve(ubuntu2604)));
    }

    @Test
    public void testChainKeepsOrderAndSkipsUnsupported() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 24L);
        addGuestOs(24L, 22L);
        addGuestOs(22L, null);
        // 26.04 unsupported, 24.04 and 22.04 supported
        addMapping(24L, "ubuntu2404");
        addMapping(22L, "ubuntu2204");
        assertEquals(Arrays.asList("ubuntu2404", "ubuntu2204"), names(resolve(ubuntu2604)));
    }

    @Test
    public void testChainSkipsMiddleWithoutMapping() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 24L);
        addGuestOs(24L, 22L);
        addGuestOs(22L, null);
        addMapping(26L, "ubuntu2604");
        addMapping(22L, "ubuntu2204");
        assertEquals(Arrays.asList("ubuntu2604", "ubuntu2204"), names(resolve(ubuntu2604)));
    }

    @Test
    public void testChainStopsWhenPreviousIsNull() {
        GuestOSVO ubuntu2204 = addGuestOs(22L, null);
        addGuestOs(20L, null);
        addMapping(20L, "ubuntu2004");
        assertTrue(resolve(ubuntu2204).isEmpty());
    }

    @Test
    public void testChainStopsWhenPreviousGuestOsMissing() {
        GuestOSVO ubuntu2604 = addGuestOs(26L, 99L);
        // id 99 does not exist
        when(guestOsDao.findByIdIncludingRemoved(99L)).thenReturn(null);
        addMapping(26L, "ubuntu2604");
        assertEquals(Arrays.asList("ubuntu2604"), names(resolve(ubuntu2604)));
    }

    @Test
    public void testCycleTerminates() {
        GuestOSVO a = addGuestOs(1L, 2L);
        addGuestOs(2L, 1L);
        addMapping(1L, "a");
        addMapping(2L, "b");
        assertEquals(Arrays.asList("a", "b"), names(resolve(a)));
    }

    @Test
    public void testSelfReferenceTerminates() {
        GuestOSVO a = addGuestOs(1L, 1L);
        addMapping(1L, "a");
        assertEquals(Arrays.asList("a"), names(resolve(a)));
    }
}
