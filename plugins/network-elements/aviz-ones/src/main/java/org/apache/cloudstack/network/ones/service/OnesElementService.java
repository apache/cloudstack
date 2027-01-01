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

package org.apache.cloudstack.network.ones.service;

import java.util.List;

import org.apache.cloudstack.network.ones.api.command.AddOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.command.DeleteOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.command.ListOnesProvidersCmd;
import org.apache.cloudstack.network.ones.api.command.UpdateOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.response.OnesProviderResponse;
import org.apache.cloudstack.network.ones.dao.OnesProviderVO;

import com.cloud.utils.component.PluggableService;

public interface OnesElementService extends PluggableService {

    OnesProviderVO addOnesProvider(AddOnesProviderCmd cmd);

    OnesProviderResponse createOnesProviderResponse(OnesProviderVO onesProviderVO);

    boolean deleteOnesProvider(DeleteOnesProviderCmd cmd);

    OnesProviderVO updateOnesProvider(UpdateOnesProviderCmd cmd);

    List<OnesProviderVO> listOnesProviders(ListOnesProvidersCmd cmd);
}
