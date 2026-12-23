/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.cloud.hypervisor.kvm.resource.wrapper;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.MergeDiskOnlyVmSnapshotCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import org.apache.cloudstack.storage.to.DeltaMergeTreeTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtMergeDiskOnlyVMSnapshotCommandWrapperTest {

    @Mock
    private LibvirtComputingResource resourceMock;

    @Mock
    private DeltaMergeTreeTO deltaMergeTreeTOMock;

    @Mock
    private VolumeObjectTO volumeObjectTOMock;

    @Spy
    private LibvirtMergeDiskOnlyVMSnapshotCommandWrapper wrapperSpy;

    @Test
    public void executeTestStoppedVmWithoutWaitUsesAgentTimeout() throws Exception {
        MergeDiskOnlyVmSnapshotCommand cmd = new MergeDiskOnlyVmSnapshotCommand(List.of(deltaMergeTreeTOMock), false, "vm");
        doReturn(259200000L).when(resourceMock).getDeltaMergeTimeoutInMillis(0);

        Answer answer = wrapperSpy.execute(cmd, resourceMock);

        assertTrue(answer.getResult());
        verify(resourceMock).mergeDeltaForStoppedVm(Mockito.eq(deltaMergeTreeTOMock), Mockito.longThat(timeout -> timeout > 0));
    }

    @Test
    public void executeTestRunningVmUsesCommandWait() throws Exception {
        MergeDiskOnlyVmSnapshotCommand cmd = new MergeDiskOnlyVmSnapshotCommand(List.of(deltaMergeTreeTOMock), true, "vm");
        cmd.setWait(10800);
        doReturn(10800000L).when(resourceMock).getDeltaMergeTimeoutInMillis(10800);
        doReturn(volumeObjectTOMock).when(deltaMergeTreeTOMock).getVolumeObjectTO();

        Answer answer = wrapperSpy.execute(cmd, resourceMock);

        assertTrue(answer.getResult());
        verify(resourceMock).mergeDeltaForRunningVm(Mockito.eq(deltaMergeTreeTOMock), Mockito.eq("vm"), Mockito.eq(volumeObjectTOMock),
                Mockito.longThat(timeout -> timeout > 0 && timeout <= 10800000L));
    }

    @Test
    public void executeTestNoTimeLeftFailsWithoutMerging() throws Exception {
        MergeDiskOnlyVmSnapshotCommand cmd = new MergeDiskOnlyVmSnapshotCommand(List.of(deltaMergeTreeTOMock), false, "vm");
        doReturn(0L).when(resourceMock).getDeltaMergeTimeoutInMillis(0);

        Answer answer = wrapperSpy.execute(cmd, resourceMock);

        assertFalse(answer.getResult());
        verify(resourceMock, never()).mergeDeltaForStoppedVm(any(), anyLong());
    }
}
