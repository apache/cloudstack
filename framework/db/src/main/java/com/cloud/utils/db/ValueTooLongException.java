// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// the License.  You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.utils.db;

import com.cloud.utils.exception.CloudRuntimeException;

/**
 * Thrown instead of cutting a String short when it is written to a column that is too small for it,
 * and refusing such values is configured (see {@link GenericDaoBase#setRefusingValuesTooLong}).
 */
public class ValueTooLongException extends CloudRuntimeException {

    private static final long serialVersionUID = 2457315306104523178L;

    public ValueTooLongException(String fieldName, int valueLength, int maxLength) {
        super(String.format("The value for '%s' is %d characters long; at most %d characters are allowed.", fieldName, valueLength, maxLength));
    }
}
