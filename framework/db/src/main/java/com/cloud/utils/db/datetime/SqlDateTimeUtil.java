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
package com.cloud.utils.db.datetime;

import java.sql.Timestamp;

/**
 * Helpers for binding dates to DATETIME/TIME columns, which have no fractional seconds.
 * The MySQL driver sends milliseconds to the server, which rounds rather than truncates them
 * (e.g. 10:59:59.999 is stored as 11:00:00), so values are cut to whole seconds before binding.
 */
public final class SqlDateTimeUtil {

    private SqlDateTimeUtil() {
    }

    /**
     * Drops the sub-second part of an epoch-millis value, rounding towards the past.
     */
    public static long truncateToSeconds(long millis) {
        return Math.floorDiv(millis, 1000L) * 1000L;
    }

    public static Timestamp toWholeSecondTimestamp(long millis) {
        return new Timestamp(truncateToSeconds(millis));
    }
}
