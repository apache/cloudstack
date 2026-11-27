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

package org.apache.cloudstack.network.ones.agent.api;

import java.util.List;

import com.cloud.agent.api.Command;

/**
 * Maps to ONES "Deallocate Servers" (operation=DELETE):
 * PATCH /fabrics/{fabricName}/tenants/{tenantName}
 */
public class DeallocateOnesServersCommand extends Command {

    private final String fabricName;
    private final String tenantName;
    private final List<String> serverNames;

    public DeallocateOnesServersCommand(final String fabricName, final String tenantName, final List<String> serverNames) {
        this.fabricName = fabricName;
        this.tenantName = tenantName;
        this.serverNames = serverNames;
    }

    @Override
    public boolean executeInSequence() {
        return true;
    }

    public String getFabricName() {
        return fabricName;
    }

    public String getTenantName() {
        return tenantName;
    }

    public List<String> getServerNames() {
        return serverNames;
    }
}
