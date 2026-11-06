//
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
//

package org.apache.cloudstack.utils.identity;



import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.component.ComponentLifecycle;
import com.cloud.utils.component.SystemIntegrityChecker;
import com.cloud.utils.exception.CloudRuntimeException;

// Holds the management server ID and shares it with other CloudStack components
public class ManagementServerNode extends AdapterBase implements SystemIntegrityChecker {

    // Keep the ID after it has been loaded successfully
    private static Long s_nodeId;

    // Register this component to run early during CloudStack startup
    public ManagementServerNode() {
        setRunLevel(ComponentLifecycle.RUN_LEVEL_FRAMEWORK_BOOTSTRAP);
    }

    // A valid server ID must be greater than zero
    @Override
    public void check() {
        if (getManagementServerId() <= 0) {
            throw new CloudRuntimeException("Unable to get the management server node id");
        }
    }

    // Return the ID loaded by start without reading a file or the database
    public static synchronized long getManagementServerId() {
        if (s_nodeId == null) {
            throw new CloudRuntimeException("Management server ID has not been initialized; start ManagementServerNode first");
        }
        return s_nodeId;
    }

    // Load the ID during startup before other components need it
    @Override
    public boolean start() {
        synchronized (ManagementServerNode.class) {
            try {
                if (s_nodeId == null) {
                    s_nodeId = ManagementServerId.get();
                }
                check();
            } catch (Exception e) {
                logger.error("Unable to initialize the management server ID", e);
                throw new CloudRuntimeException("Unable to initialize the management server ID", e);
            }
        }
        return true;
    }
}
