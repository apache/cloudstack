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
package com.cloud.hypervisor.kvm.storage;

import java.util.Collections;
import java.util.Map;

import com.cloud.storage.Storage.StoragePoolType;

/**
 * KVM pool for {@link StoragePoolType#OntapFC}.
 *
 * <p>Every operation delegates to {@link OntapFcStorageAdaptor} through {@link IscsiAdmStoragePool}, which is the
 * pool base class the ONTAP adaptors already share. The only FC-specific addition is {@link #getDetails()}: it
 * carries the host's discovered {@code host.fc.wwpns} back to the management server in the
 * {@code ModifyStoragePoolAnswer}, where {@code OntapHostListener} persists it.
 */
public class OntapFcStoragePool extends IscsiAdmStoragePool {

    private final Map<String, String> details;

    OntapFcStoragePool(String uuid, String host, int port, StoragePoolType storagePoolType,
                       StorageAdaptor storageAdaptor, Map<String, String> details) {
        super(uuid, host, port, storagePoolType, storageAdaptor);
        this.details = Collections.unmodifiableMap(details == null ? Collections.emptyMap() : details);
    }

    @Override
    public Map<String, String> getDetails() {
        return details;
    }
}
