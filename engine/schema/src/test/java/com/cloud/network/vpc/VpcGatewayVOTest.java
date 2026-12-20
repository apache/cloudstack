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
package com.cloud.network.vpc;

import org.junit.Assert;
import org.junit.Test;

public class VpcGatewayVOTest {

    private VpcGatewayVO newGateway() {
        return new VpcGatewayVO("10.0.0.2", VpcGateway.Type.Private, 1L, 1L, 1L, "vlan://100",
                "10.0.0.1", "255.255.255.0", 1L, 1L, false, 1L);
    }

    @Test
    public void newGatewayHasNoDescription() {
        Assert.assertNull(newGateway().getDescription());
    }

    @Test
    public void setDescriptionIsReturnedByGetDescription() {
        VpcGatewayVO gateway = newGateway();
        gateway.setDescription("link to the finance office");

        Assert.assertEquals("link to the finance office", gateway.getDescription());
    }

    @Test
    public void descriptionCanBeClearedAgain() {
        VpcGatewayVO gateway = newGateway();
        gateway.setDescription("temporary");
        gateway.setDescription(null);

        Assert.assertNull(gateway.getDescription());
    }
}
