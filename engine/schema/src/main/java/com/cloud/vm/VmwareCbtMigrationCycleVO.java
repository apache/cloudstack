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
package com.cloud.vm;

import org.apache.cloudstack.vm.VmwareCbtMigrationCycle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import java.util.Date;
import java.util.UUID;

@Entity
@Table(name = "vmware_cbt_migration_cycle")
public class VmwareCbtMigrationCycleVO implements VmwareCbtMigrationCycle {

    public VmwareCbtMigrationCycleVO() {
        uuid = UUID.randomUUID().toString();
    }

    public VmwareCbtMigrationCycleVO(long migrationId, int cycleNumber) {
        this();
        this.migrationId = migrationId;
        this.cycleNumber = cycleNumber;
        this.state = State.Created;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private long id;

    @Column(name = "uuid")
    private String uuid;

    @Column(name = "migration_id")
    private long migrationId;

    @Column(name = "cycle_number")
    private int cycleNumber;

    @Column(name = "snapshot_moref")
    private String snapshotMor;

    @Column(name = "changed_bytes")
    private Long changedBytes;

    @Column(name = "dirty_rate")
    private Long dirtyRate;

    @Column(name = "duration")
    private Long duration;

    @Column(name = "state")
    @Enumerated(value = EnumType.STRING)
    private State state;

    @Column(name = "description")
    private String description;

    @Column(name = "created")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date created;

    @Column(name = "updated")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date updated;

    @Column(name = "removed")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date removed;

    @Override
    public long getId() {
        return id;
    }

    @Override
    public String getUuid() {
        return uuid;
    }

    public long getMigrationId() {
        return migrationId;
    }

    public int getCycleNumber() {
        return cycleNumber;
    }

    public String getSnapshotMor() {
        return snapshotMor;
    }

    public void setSnapshotMor(String snapshotMor) {
        this.snapshotMor = snapshotMor;
    }

    public Long getChangedBytes() {
        return changedBytes;
    }

    public void setChangedBytes(Long changedBytes) {
        this.changedBytes = changedBytes;
    }

    public Long getDirtyRate() {
        return dirtyRate;
    }

    public void setDirtyRate(Long dirtyRate) {
        this.dirtyRate = dirtyRate;
    }

    public Long getDuration() {
        return duration;
    }

    public void setDuration(Long duration) {
        this.duration = duration;
    }

    public State getState() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Date getCreated() {
        return created;
    }

    public Date getUpdated() {
        return updated;
    }

    public void setUpdated(Date updated) {
        this.updated = updated;
    }
}
