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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.cloud.agent.api.MigrateCommand;

public class KvmPendingMigrationsTest {

    private static final String VM_NAME = "i-2-3-VM";

    private final KvmPendingMigrations migrations = new KvmPendingMigrations();

    private static MigrateCommand migrationOf(final String vmName) {
        return new MigrateCommand(vmName, "192.0.2.10", false, null, false);
    }

    @Test
    public void migrationsReceivedBeforeTheLossAreAbandonedUntilTheyEnd() {
        final MigrateCommand first = migrationOf(VM_NAME);
        final MigrateCommand second = migrationOf(VM_NAME);
        migrations.received(first);
        migrations.received(second);
        assertFalse(migrations.isAbandoned(first));

        migrations.abandonAll();
        assertTrue(migrations.isAbandoned(first));
        assertTrue(migrations.isAbandoned(second));

        migrations.finished(first);
        assertFalse(migrations.isAbandoned(first));
        assertTrue(migrations.isAbandoned(second));
    }

    @Test
    public void onlyTheGivenMigrationIsAbandonedUntilItEnds() {
        final MigrateCommand late = migrationOf(VM_NAME);
        final MigrateCommand other = migrationOf(VM_NAME);
        migrations.received(late);
        migrations.received(other);

        migrations.abandon(late);
        assertTrue(migrations.isAbandoned(late));
        assertFalse(migrations.isAbandoned(other));

        migrations.finished(late);
        migrations.abandon(late);
        assertFalse(migrations.isAbandoned(late));
    }
}
