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
package org.apache.cloudstack.threadcontext;

import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

public class ThreadContextUtilTest {

    @After
    public void tearDown() {
        ThreadContext.clearMap();
    }

    @Test
    public void uuidOfAnApiCommandIsSetUnlessOneIsPresent() {
        ThreadContextUtil.extractAndSetUuidFromCmdInfo("{\"uuid\":\"7b7f\",\"httpmethod\":\"POST\"}");
        Assert.assertEquals("7b7f", ThreadContext.get(ThreadContextUtil.MDC_UUID_KEY));
        ThreadContextUtil.extractAndSetUuidFromCmdInfo("{\"uuid\":\"second\"}");
        Assert.assertEquals("7b7f", ThreadContext.get(ThreadContextUtil.MDC_UUID_KEY));
    }

    @Test
    public void nestedJsonStillGivesTheTopLevelUuid() {
        // parsing nested JSON as Map<String,String> used to throw and log a WARN with the payload
        Assert.assertEquals("abc", ThreadContextUtil.uuidFromCmdInfo(
                "{\"uuid\":\"abc\",\"rawParams\":{\"VmPassword\":\"secret\"},\"avoids\":[1,2]}"));
    }

    @Test
    public void noUuidIsNotAnError() {
        // VM work jobs store a base64 Java-serialized work order
        ThreadContextUtil.extractAndSetUuidFromCmdInfo("rO0ABXNyABhjb20uY2xvdWQudm0uVm1Xb3JrU3RhcnQ=");
        Assert.assertNull(ThreadContext.get(ThreadContextUtil.MDC_UUID_KEY));
        Assert.assertNull(ThreadContextUtil.uuidFromCmdInfo("{\"uuid\":{\"id\":1}}"));
        Assert.assertNull(ThreadContextUtil.uuidFromCmdInfo("{\"name\":\"x\"}"));
        Assert.assertNull(ThreadContextUtil.uuidFromCmdInfo("{\"uuid\":"));
        Assert.assertNull(ThreadContextUtil.uuidFromCmdInfo("[\"uuid\"]"));
        Assert.assertNull(ThreadContextUtil.uuidFromCmdInfo(null));
    }
}
