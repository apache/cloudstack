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
package com.cloud.utils.concurrency;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

/**
 * Runs with log4j2.isThreadContextMapInheritable=true (see pom.xml): a new thread copies its creator's MDC.
 */
public class NamedThreadFactoryTest {

    @After
    public void tearDown() {
        ThreadContext.clearAll();
    }

    @Test
    public void poolThreadsDoNotKeepTheCreatingRequestsIds() throws Exception {
        ThreadContext.put("traceid", "request-A");
        ThreadContext.put("logcontextid", "ctx-A");
        ExecutorService pool = Executors.newSingleThreadExecutor(new NamedThreadFactory("Test"));
        try {
            AtomicReference<Map<String, String>> seen = new AtomicReference<>();
            pool.submit(() -> seen.set(ThreadContext.getImmutableContext())).get(10, TimeUnit.SECONDS);
            Assert.assertTrue("pool thread inherited " + seen.get(), seen.get().isEmpty());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void plainChildThreadsStillInherit() throws Exception {
        // the inheritance the management server relies on for threads spawned by a request
        ThreadContext.put("traceid", "request-B");
        AtomicReference<String> seen = new AtomicReference<>();
        Thread t = new Thread(() -> seen.set(ThreadContext.get("traceid")));
        t.start();
        t.join();
        Assert.assertEquals("request-B", seen.get());
    }

    @Test
    public void perRequestPoolThreadsKeepTheRequestsIds() throws Exception {
        // a pool created for one request and shut down afterwards: its agent commands carry the request's ids
        ThreadContext.put("traceid", "request-C");
        ExecutorService pool = Executors.newSingleThreadExecutor(new NamedThreadFactory("PerRequest", true));
        try {
            AtomicReference<String> seen = new AtomicReference<>();
            pool.submit(() -> seen.set(ThreadContext.get("traceid"))).get(10, TimeUnit.SECONDS);
            Assert.assertEquals("request-C", seen.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
