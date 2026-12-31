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
package org.apache.cloudstack.api.command.user.vpc;

import org.apache.cloudstack.api.command.admin.vpc.CreatePrivateGatewayByAdminCmd;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

public class CreatePrivateGatewayCmdTest {

    @Test
    public void getDescriptionReturnsTheValueOfTheDescriptionParameter() {
        CreatePrivateGatewayCmd cmd = new CreatePrivateGatewayCmd();
        ReflectionTestUtils.setField(cmd, "description", "link to the finance office");

        Assert.assertEquals("link to the finance office", cmd.getDescription());
    }

    @Test
    public void getDescriptionReturnsNullWhenTheParameterIsNotProvided() {
        CreatePrivateGatewayCmd cmd = new CreatePrivateGatewayCmd();

        Assert.assertNull(cmd.getDescription());
    }

    @Test
    public void adminCommandInheritsTheDescriptionParameter() {
        CreatePrivateGatewayByAdminCmd cmd = new CreatePrivateGatewayByAdminCmd();
        ReflectionTestUtils.setField(cmd, "description", "admin gateway");

        Assert.assertEquals("admin gateway", cmd.getDescription());
    }
}
