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

package org.apache.cloudstack.network.ones.client;

import org.apache.cloudstack.network.ones.agent.api.AllocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantAnswer;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantCommand;
import org.apache.cloudstack.network.ones.agent.api.DeallocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.DeleteOnesTenantCommand;

import com.cloud.agent.api.Answer;

/**
 * REST client for the Aviz ONES Fabric Manager tenant API: logs in with a ONES user and sends
 * the session token as a bearer token over verified TLS, optionally with a client certificate.
 */
public interface OnesApiClient {

    CreateOnesTenantAnswer createTenant(CreateOnesTenantCommand cmd);

    Answer deleteTenant(DeleteOnesTenantCommand cmd);

    Answer allocateServers(AllocateOnesServersCommand cmd);

    Answer deallocateServers(DeallocateOnesServersCommand cmd);

    /**
     * GET /fabrics - used as a lightweight reachability/credential check when a provider is registered.
     */
    boolean isReachable();
}
