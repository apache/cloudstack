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
package org.apache.cloudstack.context;

import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

public class LogContextTest {

    @After
    public void clearThreadContext() {
        ThreadContext.clearMap();
    }

    @Test
    public void putContextParameterSetsAndRemovesTheThreadContextEntry() {
        LogContext context = new LogContext();

        context.putContextParameter("key", "value");
        Assert.assertEquals("value", ThreadContext.get("key"));
        Assert.assertEquals("value", context.getContextParameter("key"));

        context.putContextParameter("key", null);
        Assert.assertFalse(ThreadContext.containsKey("key"));
        Assert.assertNull(context.getContextParameter("key"));
    }
}
