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

package com.cloud.network;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.apache.cloudstack.api.InternalIdentity;

@Entity
@Table(name = "nicira_nvp_router_map")
public class NiciraNvpRouterMappingVO implements InternalIdentity {
    //FIXME the ddl for this table should be in one of the upgrade scripts
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private long id;

    @Column(name = "logicalrouter_uuid")
    private String logicalRouterUuid;

    @Column(name = "network_id")
    private long networkId;

    public NiciraNvpRouterMappingVO() {
    }

    public NiciraNvpRouterMappingVO(final String logicalRouterUuid, final long networkId) {
        this.logicalRouterUuid = logicalRouterUuid;
        this.networkId = networkId;
    }

    public NiciraNvpRouterMappingVO(final long id, final String logicalRouterUuid, final long networkId) {
        this.id = id;
        this.logicalRouterUuid = logicalRouterUuid;
        this.networkId = networkId;
    }

    @Override
    public long getId() {
        return id;
    }

    public void setId(final long id) {
        this.id = id;
    }

    public String getLogicalRouterUuid() {
        return logicalRouterUuid;
    }

    public void setLogicalRouterUuid(final String logicalRouterUuid) {
        this.logicalRouterUuid = logicalRouterUuid;
    }

    public long getNetworkId() {
        return networkId;
    }

    public void setNetworkId(final long networkId) {
        this.networkId = networkId;
    }

}
