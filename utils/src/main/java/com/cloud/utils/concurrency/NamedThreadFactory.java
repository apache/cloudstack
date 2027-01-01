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

package com.cloud.utils.concurrency;

import java.util.concurrent.ThreadFactory;

import org.apache.logging.log4j.ThreadContext;

public class NamedThreadFactory implements ThreadFactory {
    private int _number;
    private final String _name;
    private final boolean _inheritLogContext;

    public NamedThreadFactory(String name) {
        this(name, false);
    }

    /**
     * @param inheritLogContext {@code true} only for a pool created for one request and shut down after it:
     *                          its threads keep the request's log and trace ids. Long-lived pools must not.
     */
    public NamedThreadFactory(String name, boolean inheritLogContext) {
        _name = name;
        _number = 1;
        _inheritLogContext = inheritLogContext;
    }

    /**
     * Pool threads start with an empty ThreadContext: with the inheritable MDC the management server enables,
     * they would otherwise keep the ids of the request that happened to create them for the rest of their life.
     */
    @Override
    public synchronized Thread newThread(Runnable r) {
        if (_inheritLogContext) {
            return new Thread(r, _name + "-" + _number++);
        }
        return new Thread(() -> {
            ThreadContext.clearAll();
            r.run();
        }, _name + "-" + _number++);
    }

}
