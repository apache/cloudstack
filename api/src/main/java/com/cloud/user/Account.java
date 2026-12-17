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
package com.cloud.user;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.utils.StringUtils;
import org.apache.cloudstack.acl.ControlledEntity;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.Identity;
import org.apache.cloudstack.api.InternalIdentity;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.EnumUtils;

import java.util.Arrays;
import java.util.Date;
import java.util.stream.Collectors;

public interface Account extends ControlledEntity, InternalIdentity, Identity {

    /**
     *  Account states.
     * */
    enum State {
        DISABLED, ENABLED, LOCKED, REMOVED;

        /**
         * The toString method was overridden to maintain consistency in the DB, as the GenericDaoBase uses toString in the enum value to make the sql statements
         * and previously the enum was in lowercase.
         * */
        @Override
        public String toString(){
            return super.toString().toLowerCase();
        }

        /**
         * This method was created to maintain backwards compatibility to the DB schema. Unfortunately we can't override the valueOf method.
         * */
        public static State getValueOf(String name){
            return State.valueOf(name.toUpperCase());
        }

    }

    /**
     * Account types.
     * */
    enum Type {
        NORMAL, ADMIN, DOMAIN_ADMIN, RESOURCE_DOMAIN_ADMIN, READ_ONLY_ADMIN, PROJECT, UNKNOWN;

        public static Type getFromValue(Integer type){
            Type[] types = Type.values();

            if (type == null || !ArrayUtils.isArrayIndexValid(types, type) || type.equals(Type.UNKNOWN.ordinal())) {
                return null;
            }

            return types[type];
        }

        /**
         * Reads the account type given to an API parameter, as an ordinal ("1") or a name ("admin", case-insensitive).
         * Returns null when no value is given, and throws when the value is not a valid type.
         */
        public static Type getFromParameter(String value) {
            if (StringUtils.isBlank(value)) {
                return null;
            }

            Type type = null;
            if (StringUtils.isNumeric(value)) {
                try {
                    type = getFromValue(Integer.parseInt(value));
                } catch (NumberFormatException e) {
                    // Too large to be an ordinal; reported as an invalid value below.
                }
            } else {
                type = EnumUtils.getEnumIgnoreCase(Type.class, value);
            }

            if (type == null || type == UNKNOWN) {
                throw new InvalidParameterValueException(String.format("Invalid value [%s] for parameter [%s]. Valid values are: %s.",
                        value, ApiConstants.ACCOUNT_TYPE, getValidParameterValues()));
            }

            return type;
        }

        private static String getValidParameterValues() {
            return Arrays.stream(Type.values())
                    .filter(type -> type != UNKNOWN)
                    .map(type -> String.format("%d or %s", type.ordinal(), type.name()))
                    .collect(Collectors.joining(", "));
        }
    }

    public static final long ACCOUNT_ID_SYSTEM = 1;
    public static final long ACCOUNT_ID_ADMIN = 2;

    public String getAccountName();

    public Type getType();

    public Long getRoleId();

    public State getState();

    public Date getCreated();

    public Date getRemoved();

    public String getNetworkDomain();

    @Override
    public String getUuid();

    boolean isDefault();

    public void setApiKeyAccess(Boolean apiKeyAccess);

    public Boolean getApiKeyAccess();

}
