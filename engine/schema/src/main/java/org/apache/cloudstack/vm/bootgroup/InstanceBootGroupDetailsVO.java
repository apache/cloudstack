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

package org.apache.cloudstack.vm.bootgroup;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.apache.cloudstack.api.ResourceDetail;

/**
 * Per-boot-group override of the global readiness ConfigKeys. {@code name} is the exact ConfigKey
 * key string, so override resolution needs no separate key-mapping.
 */
@Entity
@Table(name = "instance_boot_group_details")
public class InstanceBootGroupDetailsVO implements ResourceDetail {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private long id;

    @Column(name = "boot_group_id")
    private long resourceId;

    @Column(name = "name")
    private String name;

    @Column(name = "value")
    private String value;

    @Column(name = "display")
    private boolean display = true;

    protected InstanceBootGroupDetailsVO() {
    }

    public InstanceBootGroupDetailsVO(long bootGroupId, String name, String value) {
        this.resourceId = bootGroupId;
        this.name = name;
        this.value = value;
    }

    public InstanceBootGroupDetailsVO(long bootGroupId, String name, String value, boolean display) {
        this(bootGroupId, name, value);
        this.display = display;
    }

    @Override
    public long getId() {
        return id;
    }

    public long getResourceId() {
        return resourceId;
    }

    public String getName() {
        return name;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    @Override
    public boolean isDisplay() {
        return display;
    }
}
