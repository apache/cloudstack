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

package org.apache.cloudstack.hypervisor.lxd;

import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.host.HostVO;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.hypervisor.HypervisorGuru;
import com.cloud.hypervisor.HypervisorGuruBase;
import com.cloud.storage.GuestOSHypervisorVO;
import com.cloud.storage.GuestOSVO;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.GuestOSHypervisorDao;
import com.cloud.vm.VirtualMachineProfile;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Component;

import javax.inject.Inject;

@Component
public class LxdGuru extends HypervisorGuruBase implements HypervisorGuru {
    private static final Logger s_logger = LogManager.getLogger(LxdGuru.class);

    @Inject
    protected GuestOSDao _guestOsDao;
    @Inject
    protected GuestOSHypervisorDao _guestOsHypervisorDao;

    public LxdGuru() {
        super();
    }

    @Override
    public HypervisorType getHypervisorType() {
        return HypervisorType.LXD;
    }

    @Override
    public VirtualMachineTO implement(VirtualMachineProfile vm) {
        s_logger.debug("Implementing VirtualMachineTO for LXD/Incus container: {}", vm.getInstanceName());
        VirtualMachineTO to = toVirtualMachineTO(vm);

        if (_guestOsDao != null && vm.getVirtualMachine() != null) {
            GuestOSVO guestOS = _guestOsDao.findByIdIncludingRemoved(vm.getVirtualMachine().getGuestOSId());
            if (guestOS != null) {
                to.setOs(guestOS.getDisplayName());
            }

            HostVO host = hostDao != null ? hostDao.findById(vm.getVirtualMachine().getHostId()) : null;
            GuestOSHypervisorVO guestOsMapping = null;
            if (host != null && guestOS != null && _guestOsHypervisorDao != null) {
                guestOsMapping = _guestOsHypervisorDao.findByOsIdAndHypervisor(guestOS.getId(), getHypervisorType().toString(), host.getHypervisorVersion());
            }
            if (guestOsMapping == null || host == null) {
                to.setPlatformEmulator("Other");
            } else {
                to.setPlatformEmulator(guestOsMapping.getGuestOsName());
            }
        }

        return to;
    }

    @Override
    public boolean trackVmHostChange() {
        return true;
    }
}
