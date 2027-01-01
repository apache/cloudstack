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
package org.apache.cloudstack.api.command.user.loadbalancer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import org.apache.cloudstack.api.ApiConstants.VMDetails;
import org.apache.cloudstack.api.ResponseGenerator;
import org.apache.cloudstack.api.ResponseObject.ResponseView;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.cloud.network.lb.LoadBalancingRulesService;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.db.EntityManager;
import com.cloud.vm.VirtualMachine;

public class ListLoadBalancerRuleInstancesCmdTest {

    private static final String VM_UUID = "vm-uuid";

    private ListLoadBalancerRuleInstancesCmd cmd;
    private ResponseGenerator responseGenerator;
    private LoadBalancingRulesService lbService;
    private EntityManager entityManager;
    private UserVm userVm;

    @Before
    public void setUp() {
        responseGenerator = mock(ResponseGenerator.class);
        lbService = mock(LoadBalancingRulesService.class);
        entityManager = mock(EntityManager.class);
        userVm = mock(UserVm.class);

        cmd = spy(ListLoadBalancerRuleInstancesCmd.class);
        cmd._responseGenerator = responseGenerator;
        cmd._lbService = lbService;
        cmd._entityMgr = entityManager;

        List<? extends UserVm> vms = Collections.singletonList(userVm);
        Pair<List<? extends UserVm>, List<String>> vmsAndStates = new Pair<>(vms, Collections.singletonList("Active"));
        doReturn(vmsAndStates).when(lbService).listLoadBalancerInstances(cmd);

        UserVmResponse vmResponse = new UserVmResponse();
        vmResponse.setId(VM_UUID);
        when(responseGenerator.createUserVmResponse(any(ResponseView.class), eq("loadbalancerruleinstance"), any(EnumSet.class), any(UserVm[].class)))
                .thenReturn(Collections.singletonList(vmResponse));
    }

    private EnumSet<VMDetails> allDetailsExceptStats() {
        EnumSet<VMDetails> details = EnumSet.allOf(VMDetails.class);
        details.remove(VMDetails.stats);
        details.remove(VMDetails.all);
        return details;
    }

    @SuppressWarnings("unchecked")
    private EnumSet<VMDetails> executeAndCaptureDetails() {
        cmd.execute();
        ArgumentCaptor<EnumSet> detailsCaptor = ArgumentCaptor.forClass(EnumSet.class);
        verify(responseGenerator).createUserVmResponse(any(ResponseView.class), eq("loadbalancerruleinstance"), detailsCaptor.capture(), any(UserVm[].class));
        return detailsCaptor.getValue();
    }

    private void setUpListLbVmIps() {
        doReturn(true).when(cmd).isListLbVmip();
        doReturn(1L).when(cmd).getId();
        VirtualMachine vm = mock(VirtualMachine.class);
        when(vm.getId()).thenReturn(2L);
        when(entityManager.findByUuid(VirtualMachine.class, VM_UUID)).thenReturn(vm);
        when(lbService.listLbVmIpAddress(anyLong(), anyLong())).thenReturn(Collections.singletonList("10.1.1.10"));
    }

    @Test
    public void getDetailsReturnsAllWhenStatsAreReturnedOnVmList() {
        doReturn(true).when(cmd).isReturnVmStatsOnVmList();
        Assert.assertEquals(EnumSet.of(VMDetails.all), cmd.getDetails());
    }

    @Test
    public void getDetailsLeavesOutStatsWhenStatsAreNotReturnedOnVmList() {
        doReturn(false).when(cmd).isReturnVmStatsOnVmList();
        EnumSet<VMDetails> details = cmd.getDetails();
        Assert.assertEquals(allDetailsExceptStats(), details);
        Assert.assertTrue(details.contains(VMDetails.servoff));
    }

    @Test
    public void isReturnVmStatsOnVmListIsTrueByDefault() {
        Assert.assertTrue(cmd.isReturnVmStatsOnVmList());
    }

    @Test
    public void executeWithoutLbVmIpsPassesAllDetailsByDefault() {
        doReturn(true).when(cmd).isReturnVmStatsOnVmList();
        Assert.assertEquals(EnumSet.of(VMDetails.all), executeAndCaptureDetails());
    }

    @Test
    public void executeWithoutLbVmIpsLeavesOutStatsWhenSettingIsFalse() {
        doReturn(false).when(cmd).isReturnVmStatsOnVmList();
        Assert.assertEquals(allDetailsExceptStats(), executeAndCaptureDetails());
    }

    @Test
    public void executeWithLbVmIpsPassesAllDetailsByDefault() {
        setUpListLbVmIps();
        doReturn(true).when(cmd).isReturnVmStatsOnVmList();
        Assert.assertEquals(EnumSet.of(VMDetails.all), executeAndCaptureDetails());
    }

    @Test
    public void executeWithLbVmIpsLeavesOutStatsWhenSettingIsFalse() {
        setUpListLbVmIps();
        doReturn(false).when(cmd).isReturnVmStatsOnVmList();
        Assert.assertEquals(allDetailsExceptStats(), executeAndCaptureDetails());
    }
}
