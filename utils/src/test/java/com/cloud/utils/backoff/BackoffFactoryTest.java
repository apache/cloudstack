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
package com.cloud.utils.backoff;

import com.cloud.utils.backoff.impl.ConstantTimeBackoff;
import com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff;
import org.junit.Assert;
import org.junit.Test;

import java.util.Map;
import java.util.Properties;

public class BackoffFactoryTest {

    @Test
    public void testCreateRejectsUnknownClass() {
        IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class,
                () -> BackoffFactory.create(Map.of(BackoffFactory.BACKOFF_IMPLEMENTATION_KEY, "com.cloud.NoSuchBackoff")));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("com.cloud.NoSuchBackoff"));
    }

    @Test
    public void testCreateRejectsClassThatIsNotABackoff() {
        IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class,
                () -> BackoffFactory.create(Map.of(BackoffFactory.BACKOFF_IMPLEMENTATION_KEY, String.class.getName())));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains(BackoffAlgorithm.class.getName()));
    }

    @Test
    public void testCreateRejectsInvalidSettingOfTheImplementation() {
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BackoffFactory.create(Map.of(ConstantTimeBackoff.DELAY_SEC_CONFIG_KEY, "-5")));
    }

    @Test
    public void testCreateDefaultKeepsValidSettings() {
        Properties properties = new Properties();
        properties.put(BackoffFactory.BACKOFF_IMPLEMENTATION_KEY, ExponentialWithJitterBackoff.class.getName());
        properties.put(ConstantTimeBackoff.DELAY_SEC_CONFIG_KEY, "20");
        BackoffAlgorithm backoff = BackoffFactory.createDefault(properties);
        Assert.assertTrue(backoff instanceof ConstantTimeBackoff);
        Assert.assertEquals(20_000, ((ConstantTimeBackoff) backoff).getTimeToWait());
    }

    @Test
    public void testCreateDefaultFallsBackWhenSettingsAreInvalid() {
        Properties properties = new Properties();
        properties.put(ConstantTimeBackoff.DELAY_SEC_CONFIG_KEY, "-5");
        BackoffAlgorithm backoff = BackoffFactory.createDefault(properties);
        Assert.assertTrue(backoff instanceof ConstantTimeBackoff);
        Assert.assertEquals(ConstantTimeBackoff.DELAY_SEC_DEFAULT * 1000L, ((ConstantTimeBackoff) backoff).getTimeToWait());
    }
}
