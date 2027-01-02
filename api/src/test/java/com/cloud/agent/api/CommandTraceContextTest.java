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
package com.cloud.agent.api;

import com.google.gson.Gson;
import org.junit.Assert;
import org.junit.Test;

public class CommandTraceContextTest {

    // no no-arg constructor on purpose: Gson then allocates without running field initializers
    private static class NoDefaultConstructorCommand extends Command {
        NoDefaultConstructorCommand(int wait) {
            setWait(wait);
        }

        @Override
        public boolean executeInSequence() {
            return false;
        }
    }

    @Test
    public void testTraceContextSurvivesDeserializationWithoutTheMap() {
        NoDefaultConstructorCommand cmd = new Gson().fromJson("{\"wait\":1}", NoDefaultConstructorCommand.class);

        Assert.assertNull(cmd.getTraceContextParam("uuid"));
        cmd.removeTraceContextParam("uuid");
        cmd.setTraceContextParam("uuid", "abc");
        Assert.assertEquals("abc", cmd.getTraceContextParam("uuid"));
        cmd.removeTraceContextParam("uuid");
        Assert.assertNull(cmd.getTraceContextParam("uuid"));
    }
}
