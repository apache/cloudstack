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
package org.apache.cloudstack.api.response;

import org.junit.Assert;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class StaticRouteResponseTest {

    private JsonObject toJson(StaticRouteResponse response) {
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(response), JsonObject.class);
    }

    @Test
    public void descriptionIsSerialisedUnderTheDescriptionKey() {
        StaticRouteResponse response = new StaticRouteResponse();
        response.setDescription("route to the backup network");

        Assert.assertEquals("route to the backup network", toJson(response).get("description").getAsString());
    }

    @Test
    public void descriptionIsLeftOutWhenItIsNotSet() {
        StaticRouteResponse response = new StaticRouteResponse();

        Assert.assertFalse(toJson(response).has("description"));
    }
}
