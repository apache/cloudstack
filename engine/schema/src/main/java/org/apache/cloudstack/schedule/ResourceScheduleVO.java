/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.cloudstack.schedule;

import com.cloud.utils.db.GenericDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.utils.reflectiontostringbuilderutils.ReflectionToStringBuilderUtils;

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
import java.time.ZoneId;
import java.util.Date;
import java.util.TimeZone;
import java.util.UUID;

@Entity
@Table(name = "resource_schedule")
public class ResourceScheduleVO implements ResourceSchedule {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    Long id;

    @Column(name = "uuid", nullable = false)
    String uuid;

    @Column(name = "description")
    String description;

    @Enumerated(value = EnumType.STRING)
    @Column(name = "resource_type", nullable = false)
    ApiCommandResourceType resourceType;

    @Column(name = "resource_id", nullable = false)
    long resourceId;

    @Column(name = "schedule", nullable = false)
    String schedule;

    @Column(name = "timezone", nullable = false)
    String timeZone;

    @Column(name = "action", nullable = false)
    String actionName;

    @Column(name = "enabled", nullable = false)
    boolean enabled;

    @Column(name = "start_date", nullable = false)
    @Temporal(value = TemporalType.TIMESTAMP)
    Date startDate;

    @Column(name = "end_date", nullable = true)
    @Temporal(value = TemporalType.TIMESTAMP)
    Date endDate;

    @Column(name = GenericDao.CREATED_COLUMN)
    Date created;

    @Column(name = GenericDao.REMOVED_COLUMN)
    Date removed;

    public ResourceScheduleVO() {
        uuid = UUID.randomUUID().toString();
    }

    public ResourceScheduleVO(ApiCommandResourceType resourceType, long resourceId, String description, String schedule,
                              String timeZone, String action, Date startDate, Date endDate, boolean enabled) {
        uuid = UUID.randomUUID().toString();
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.description = description;
        this.schedule = schedule;
        this.timeZone = timeZone;
        this.actionName = action;
        this.startDate = startDate;
        this.endDate = endDate;
        this.enabled = enabled;
    }

    @Override
    public String toString() {
        return String.format("ResourceSchedule %s", ReflectionToStringBuilderUtils.reflectOnlySelectedFields(
                this, "id", "uuid", "resourceType", "actionName", "description", "enabled"));
    }

    @Override
    public String getUuid() {
        return uuid;
    }

    @Override
    public long getId() {
        return id;
    }

    @Override
    public ApiCommandResourceType getResourceType() {
        return resourceType;
    }

    public void setResourceType(ApiCommandResourceType resourceType) {
        this.resourceType = resourceType;
    }

    @Override
    public long getResourceId() {
        return resourceId;
    }

    public void setResourceId(long resourceId) {
        this.resourceId = resourceId;
    }

    @Override
    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    @Override
    public String getSchedule() {
        return schedule.substring(2);
    }

    public void setSchedule(String schedule) {
        this.schedule = schedule;
    }

    @Override
    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    @Override
    public String getActionName() {
        return actionName;
    }

    public void setActionName(String action) {
        this.actionName = action;
    }

    @Override
    public boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public Date getStartDate() {
        return startDate;
    }

    public void setStartDate(Date startDate) {
        this.startDate = startDate;
    }

    @Override
    public Date getEndDate() {
        return endDate;
    }

    public void setEndDate(Date endDate) {
        this.endDate = endDate;
    }

    @Override
    public ZoneId getTimeZoneId() {
        return TimeZone.getTimeZone(getTimeZone()).toZoneId();
    }

    @Override
    public Date getCreated() {
        return created;
    }
}
