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
package org.apache.cloudstack.framework.config;

import org.junit.Assert;
import org.junit.Test;

import java.util.Map;

public class ConfigKeyUtilTest {

    @Test
    public void testToMapParsesEntriesAndSkipsMalformedOnes() {
        Map<String, String> map = ConfigKeyUtil.toMap("a = 1 ; b=x=y ; broken ; c=3");
        Assert.assertEquals(Map.of("a", "1", "b", "x=y", "c", "3"), map);
    }

    @Test
    public void testToMapKeepsTheLastValueOfADuplicateKey() {
        Map<String, String> map = ConfigKeyUtil.toMap("a=1;a=2;b=3");
        Assert.assertEquals(Map.of("a", "2", "b", "3"), map);
    }

    @Test
    public void testToMapTrimsSurroundingWhitespace() {
        Map<String, String> map = ConfigKeyUtil.toMap("  backoff.implementation=x ; seconds=5 \n");
        Assert.assertEquals(Map.of("backoff.implementation", "x", "seconds", "5"), map);
    }

    @Test
    public void testToMapOfBlankIsEmpty() {
        Assert.assertTrue(ConfigKeyUtil.toMap(null).isEmpty());
        Assert.assertTrue(ConfigKeyUtil.toMap("").isEmpty());
    }
}
