//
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
//

package com.cloud.agent.api;

public class VmMigrationProgress {

    private long dataTotal;
    private long dataProcessed;
    private long dataRemaining;

    private long memoryTotal;
    private long memoryProcessed;
    private long memoryRemaining;

    private long diskTotal;
    private long diskProcessed;
    private long diskRemaining;

    private long elapsedTime;
    private long remainingTime;

    public VmMigrationProgress() {
    }

    public VmMigrationProgress(long dataTotal, long dataProcessed, long dataRemaining,
                               long memoryTotal, long memoryProcessed, long memoryRemaining,
                               long diskTotal, long diskProcessed, long diskRemaining,
                               long elapsedTime, long remainingTime) {
        this.dataTotal = dataTotal;
        this.dataProcessed = dataProcessed;
        this.dataRemaining = dataRemaining;
        this.memoryTotal = memoryTotal;
        this.memoryProcessed = memoryProcessed;
        this.memoryRemaining = memoryRemaining;
        this.diskTotal = diskTotal;
        this.diskProcessed = diskProcessed;
        this.diskRemaining = diskRemaining;
        this.elapsedTime = elapsedTime;
        this.remainingTime = remainingTime;
    }

    public long getDataTotal() {
        return dataTotal;
    }

    public long getDataProcessed() {
        return dataProcessed;
    }

    public long getDataRemaining() {
        return dataRemaining;
    }

    public long getMemoryTotal() {
        return memoryTotal;
    }

    public long getMemoryProcessed() {
        return memoryProcessed;
    }

    public long getMemoryRemaining() {
        return memoryRemaining;
    }

    public long getDiskTotal() {
        return diskTotal;
    }

    public long getDiskProcessed() {
        return diskProcessed;
    }

    public long getDiskRemaining() {
        return diskRemaining;
    }

    public long getElapsedTime() {
        return elapsedTime;
    }

    public long getRemainingTime() {
        return remainingTime;
    }
}
