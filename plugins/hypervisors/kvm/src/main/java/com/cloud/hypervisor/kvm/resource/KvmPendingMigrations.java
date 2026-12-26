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
package com.cloud.hypervisor.kvm.resource;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import com.cloud.agent.api.MigrateCommand;

/**
 * Migrations that were received and have not finished, and which of them lost their management server. Commands are
 * compared by identity, because Command.equals can be true for two different migrations.
 */
public class KvmPendingMigrations {

    private final Set<MigrateCommand> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<MigrateCommand> abandoned = Collections.newSetFromMap(new IdentityHashMap<>());

    public synchronized void received(final MigrateCommand command) {
        pending.add(command);
    }

    public synchronized void finished(final MigrateCommand command) {
        pending.remove(command);
        abandoned.remove(command);
    }

    public synchronized void abandon(final MigrateCommand command) {
        if (pending.contains(command)) {
            abandoned.add(command);
        }
    }

    public synchronized void abandonAll() {
        abandoned.addAll(pending);
    }

    public synchronized boolean isAbandoned(final MigrateCommand command) {
        return abandoned.contains(command);
    }
}
