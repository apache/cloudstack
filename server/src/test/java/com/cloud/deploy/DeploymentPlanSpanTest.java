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
package com.cloud.deploy;

import org.junit.Test;
import org.mockito.Mockito;

import com.cloud.deploy.DeploymentPlanner.ExcludeList;
import com.cloud.host.Host;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;

import io.opentelemetry.api.trace.Span;

public class DeploymentPlanSpanTest {

    private final Span span = Mockito.mock(Span.class);
    private final VirtualMachineProfile vm = Mockito.mock(VirtualMachineProfile.class);

    public DeploymentPlanSpanTest() {
        Mockito.when(span.isRecording()).thenReturn(true);
        Mockito.when(vm.getId()).thenReturn(42L);
        Mockito.when(vm.getType()).thenReturn(VirtualMachine.Type.User);
    }

    @Test
    public void theChosenHostAndTheExclusionsAreOnTheSpan() {
        Host host = Mockito.mock(Host.class);
        Mockito.when(host.getId()).thenReturn(7L);
        Mockito.when(host.getClusterId()).thenReturn(3L);
        DeployDestination dest = Mockito.mock(DeployDestination.class);
        Mockito.when(dest.getHost()).thenReturn(host);
        ExcludeList avoids = new ExcludeList();
        avoids.addHost(1L);
        avoids.addHost(2L);
        avoids.addCluster(9L);
        DeploymentPlanner planner = Mockito.mock(DeploymentPlanner.class);
        Mockito.when(planner.getName()).thenReturn("FirstFitPlanner");

        DeploymentPlanningManagerImpl.describePlan(span, vm, planner, avoids, dest, false);

        Mockito.verify(span).setAttribute("cloudstack.vm.id", 42L);
        Mockito.verify(span).setAttribute("cloudstack.vm.type", "User");
        Mockito.verify(span).setAttribute("cloudstack.deploy.planner", "FirstFitPlanner");
        Mockito.verify(span).setAttribute("cloudstack.deploy.result", "found");
        Mockito.verify(span).setAttribute("cloudstack.host.id", 7L);
        Mockito.verify(span).setAttribute("cloudstack.deploy.cluster.id", 3L);
        Mockito.verify(span).setAttribute("cloudstack.deploy.avoid.hosts", 2L);
        Mockito.verify(span).setAttribute("cloudstack.deploy.avoid.clusters", 1L);
        Mockito.verify(span).setAttribute("cloudstack.deploy.avoid.pools", 0L);
    }

    @Test
    public void aPlanningFailureIsDescribedAsAnError() {
        DeploymentPlanningManagerImpl.describePlan(span, vm, null, new ExcludeList(), null, true);
        Mockito.verify(span).setAttribute("cloudstack.deploy.result", "error");
        Mockito.verify(span).setAttribute("cloudstack.vm.id", 42L);
    }

    @Test
    public void noDestinationAndNoPlannerAreDescribedToo() {
        DeploymentPlanningManagerImpl.describePlan(span, vm, null, null, null, false);
        Mockito.verify(span).setAttribute("cloudstack.deploy.planner", "default");
        Mockito.verify(span).setAttribute("cloudstack.deploy.result", "no_destination");
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.eq("cloudstack.host.id"), Mockito.anyLong());
    }

    @Test
    public void nothingIsDoneForASpanThatIsNotRecording() {
        DeploymentPlanningManagerImpl.describePlan(Span.getInvalid(), vm, null, null, null, false);
        Mockito.verifyNoInteractions(vm);
    }
}
