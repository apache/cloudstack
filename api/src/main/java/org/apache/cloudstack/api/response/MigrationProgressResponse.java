/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.cloudstack.api.response;

import com.cloud.serializer.Param;
import com.google.gson.annotations.SerializedName;

public class MigrationProgressResponse {

    @SerializedName("datatotal")
    @Param(description = "Total data to transfer in bytes")
    private Long dataTotal;

    @SerializedName("dataprocessed")
    @Param(description = "Data transferred so far in bytes")
    private Long dataProcessed;

    @SerializedName("dataremaining")
    @Param(description = "Data remaining to transfer in bytes")
    private Long dataRemaining;

    @SerializedName("memorytotal")
    @Param(description = "Total memory to transfer in bytes")
    private Long memoryTotal;

    @SerializedName("memoryprocessed")
    @Param(description = "Memory transferred in bytes")
    private Long memoryProcessed;

    @SerializedName("memoryremaining")
    @Param(description = "Memory remaining in bytes")
    private Long memoryRemaining;

    @SerializedName("disktotal")
    @Param(description = "Total disk data to transfer in bytes")
    private Long diskTotal;

    @SerializedName("diskprocessed")
    @Param(description = "Disk data transferred in bytes")
    private Long diskProcessed;

    @SerializedName("diskremaining")
    @Param(description = "Disk data remaining in bytes")
    private Long diskRemaining;

    @SerializedName("percent")
    @Param(description = "Overall migration progress percentage")
    private Double percent;

    @SerializedName("elapsedtime")
    @Param(description = "Elapsed migration time in milliseconds")
    private Long elapsedTime;

    @SerializedName("remainingtime")
    @Param(description = "Estimated remaining migration time in milliseconds")
    private Long remainingTime;

    public Long getDataTotal() { return dataTotal; }
    public void setDataTotal(Long value) { dataTotal = value; }

    public Long getDataProcessed() { return dataProcessed; }
    public void setDataProcessed(Long value) { dataProcessed = value; }

    public Long getDataRemaining() { return dataRemaining; }
    public void setDataRemaining(Long value) { dataRemaining = value; }

    public Long getMemoryTotal() { return memoryTotal; }
    public void setMemoryTotal(Long value) { memoryTotal = value; }

    public Long getMemoryProcessed() { return memoryProcessed; }
    public void setMemoryProcessed(Long value) { memoryProcessed = value; }

    public Long getMemoryRemaining() { return memoryRemaining; }
    public void setMemoryRemaining(Long value) { memoryRemaining = value; }

    public Long getDiskTotal() { return diskTotal; }
    public void setDiskTotal(Long value) { diskTotal = value; }

    public Long getDiskProcessed() { return diskProcessed; }
    public void setDiskProcessed(Long value) { diskProcessed = value; }

    public Long getDiskRemaining() { return diskRemaining; }
    public void setDiskRemaining(Long value) { diskRemaining = value; }

    public Double getPercent() { return percent; }
    public void setPercent(Double value) { percent = value; }

    public Long getElapsedTime() { return elapsedTime; }
    public void setElapsedTime(Long value) { elapsedTime = value; }

    public Long getRemainingTime() { return remainingTime; }
    public void setRemainingTime(Long value) { remainingTime = value; }
}
