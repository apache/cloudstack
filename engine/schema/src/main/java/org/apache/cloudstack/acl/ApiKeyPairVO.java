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
package org.apache.cloudstack.acl;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.Account;
import com.cloud.utils.db.Encrypt;
import java.time.Instant;
import org.apache.cloudstack.acl.apikeypair.ApiKeyPair;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;
import org.joda.time.DateTime;

@Entity
@Table(name = "api_keypair")
public class ApiKeyPairVO implements ApiKeyPair {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "uuid", nullable = false)
    private String uuid = UUID.randomUUID().toString();

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "domain_id", nullable = false)
    private Long domainId;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "start_date")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date startDate;

    @Column(name = "end_date")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date endDate;

    @Column(name = "created", nullable = false)
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date created = Date.from(Instant.now());

    @Column(name = "description", length = 1024)
    private String description = "";

    @Column(name = "api_key", nullable = false)
    private String apiKey;

    @Encrypt
    @Column(name = "secret_key", nullable = false)
    private String secretKey;

    @Column(name = "removed")
    @Temporal(value = TemporalType.TIMESTAMP)
    private Date removed;

    public ApiKeyPairVO() {
    }

    public ApiKeyPairVO(Long id) {
        this.id = id;
    }

    public ApiKeyPairVO(Long userId, String description, Date startDate, Date endDate,
                        String apiKey, String secretKey) {
        this.userId = userId;
        this.description = description;
        this.startDate = startDate;
        this.endDate = endDate;
        this.apiKey = apiKey;
        this.secretKey = secretKey;
    }

    public ApiKeyPairVO(String name, Long userId, String description, Date startDate, Date endDate, Account account) {
        this.name = Objects.requireNonNullElseGet(name, () -> userId + " - API key pair");
        this.userId = userId;
        this.description = description;
        this.startDate = startDate;
        this.endDate = endDate;
        this.domainId = account.getDomainId();
        this.accountId = account.getAccountId();
    }

    public ApiKeyPairVO(Long id, Long userId) {
        this.id = id;
        this.userId = userId;
    }

    public void validateDate() {
        Date now = DateTime.now().toDate();
        Date keypairStart = this.getStartDate();
        Date keypairExpiration = this.getEndDate();
        if (keypairStart != null && now.compareTo(keypairStart) <= 0) {
            throw new InvalidParameterValueException(String.format("API key pair is not valid yet, start date: %s", keypairStart));
        }
        if (keypairExpiration != null && now.compareTo(keypairExpiration) >= 0) {
            throw new InvalidParameterValueException(String.format("API key pair is expired, expiration date: %s", keypairExpiration));
        }
    }

    public boolean hasEndDatePassed() {
        Date now = DateTime.now().toDate();
        Date keypairExpiration = this.getEndDate();
        return keypairExpiration != null && now.compareTo(keypairExpiration) >= 0;
    }

    public long getId() {
        return id;
    }

    public String getUuid() {
        return uuid;
    }

    public Long getUserId() {
        return userId;
    }

    public Date getStartDate() {
        return startDate;
    }

    public Date getEndDate() {
        return endDate;
    }

    public Date getCreated() {
        return created;
    }

    public String getDescription() {
        return description;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public Class<?> getEntityType() {
        return ApiKeyPair.class;
    }

    public String getName() {
        return name;
    }

    public Date getRemoved() {
        return removed;
    }

    @Override
    public long getDomainId() {
        return this.domainId;
    }

    @Override
    public long getAccountId() {
        return this.accountId;
    }

    public void setId(Long id) { this.id = id; }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public void setStartDate(Date startDate) {
        this.startDate = startDate;
    }

    public void setEndDate(Date endDate) {
        this.endDate = endDate;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void setDomainId(Long domainId) {
        this.domainId = domainId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public void setCreated(Date created) {
        this.created = created;
    }

    public void setRemoved(Date removed) {
        this.removed = removed;
    }
}
