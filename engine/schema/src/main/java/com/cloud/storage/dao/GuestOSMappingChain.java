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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import com.cloud.storage.GuestOSHypervisorVO;
import com.cloud.storage.GuestOSVO;

/**
 * Resolves the guest OS hypervisor mappings for a guest OS and its previous guest OSes
 * (see {@link GuestOSVO#getPreviousGuestOsId()}), e.g. Ubuntu 26.04 LTS -> Ubuntu 24.04 LTS.
 */
public final class GuestOSMappingChain {

    private GuestOSMappingChain() {
    }

    /**
     * Returns the mappings of the guest OS followed by the mappings of its previous guest OSes, in order.
     * Guest OSes without a mapping for the hypervisor are skipped. The first element, if any, is the
     * guest OS to use on the hypervisor; the rest are fallbacks.
     */
    public static List<GuestOSHypervisorVO> resolve(GuestOSVO guestOS, GuestOSDao guestOsDao,
                                                    Function<GuestOSVO, GuestOSHypervisorVO> mappingLookup) {
        List<GuestOSHypervisorVO> mappings = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        GuestOSVO current = guestOS;
        while (current != null && visited.add(current.getId())) {
            GuestOSHypervisorVO mapping = mappingLookup.apply(current);
            if (mapping != null) {
                mappings.add(mapping);
            }
            Long previousId = current.getPreviousGuestOsId();
            if (previousId == null) {
                break;
            }
            current = guestOsDao.findByIdIncludingRemoved(previousId);
        }
        return mappings;
    }
}
