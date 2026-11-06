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

package org.apache.cloudstack.utils.identity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

import java.lang.reflect.Field;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.cloud.utils.exception.CloudRuntimeException;

public class ManagementServerNodeTest {
    private Field idField;
    private Object previousId;

    @Before
    public void clearId() throws Exception {
        idField = ManagementServerNode.class.getDeclaredField("s_nodeId");
        idField.setAccessible(true);
        previousId = idField.get(null);
        idField.set(null, null);
    }

    @After
    public void restoreId() throws Exception {
        idField.set(null, previousId);
    }

    // Creating the component and asking too early must not read the ID
    @Test
    public void getterDoesNotLoadIdBeforeStart() {
        try (MockedStatic<ManagementServerId> ids = mockStatic(ManagementServerId.class)) {
            new ManagementServerNode();
            assertThrows(CloudRuntimeException.class, ManagementServerNode::getManagementServerId);
            ids.verifyNoInteractions();
        }
    }

    // Starting loads the ID once and shares it with every later caller
    @Test
    public void startLoadsIdOnlyOnce() {
        try (MockedStatic<ManagementServerId> ids = mockStatic(ManagementServerId.class)) {
            ids.when(ManagementServerId::get).thenReturn(111L, 222L);
            ManagementServerNode node = new ManagementServerNode();
            assertTrue(node.start());
            assertEquals(111L, ManagementServerNode.getManagementServerId());
            assertTrue(node.start());
            assertEquals(111L, ManagementServerNode.getManagementServerId());
            ids.verify(ManagementServerId::get, times(1));
        }
    }

    // A failed read gives a startup error and does not break the Java class
    @Test
    public void failedStartCanBeRetried() {
        try (MockedStatic<ManagementServerId> ids = mockStatic(ManagementServerId.class)) {
            CloudRuntimeException failure = new CloudRuntimeException("Cannot read ID file");
            ids.when(ManagementServerId::get).thenThrow(failure).thenReturn(111L);
            ManagementServerNode node = new ManagementServerNode();
            CloudRuntimeException error = assertThrows(CloudRuntimeException.class, node::start);
            assertEquals(failure, error.getCause());
            assertThrows(CloudRuntimeException.class, ManagementServerNode::getManagementServerId);
            assertTrue(node.start());
            assertEquals(111L, ManagementServerNode.getManagementServerId());
        }
    }

    // Checking an unstarted component must not secretly load the ID
    @Test
    public void integrityCheckDoesNotLoadId() {
        try (MockedStatic<ManagementServerId> ids = mockStatic(ManagementServerId.class)) {
            assertThrows(CloudRuntimeException.class, () -> new ManagementServerNode().check());
            ids.verifyNoInteractions();
        }
    }
}
