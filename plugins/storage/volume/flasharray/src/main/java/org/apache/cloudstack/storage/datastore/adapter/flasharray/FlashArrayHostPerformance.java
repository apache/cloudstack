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
package org.apache.cloudstack.storage.datastore.adapter.flasharray;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Real-time performance sample for a host, from Purity {@code GET /hosts/performance}. Only the write metrics
 * are consumed, as a management-side liveness signal for HA (see ProviderAdapter.isHostWritingToStorage).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class FlashArrayHostPerformance {
    @JsonProperty("name")
    private String name;
    @JsonProperty("writes_per_sec")
    private Long writesPerSec;
    @JsonProperty("write_bytes_per_sec")
    private Long writeBytesPerSec;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getWritesPerSec() {
        return writesPerSec;
    }

    public void setWritesPerSec(Long writesPerSec) {
        this.writesPerSec = writesPerSec;
    }

    public Long getWriteBytesPerSec() {
        return writeBytesPerSec;
    }

    public void setWriteBytesPerSec(Long writeBytesPerSec) {
        this.writeBytesPerSec = writeBytesPerSec;
    }
}
