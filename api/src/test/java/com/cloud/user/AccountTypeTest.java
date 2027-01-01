// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// the License.  You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.user;

import com.cloud.exception.InvalidParameterValueException;
import org.junit.Assert;
import org.junit.Test;

public class AccountTypeTest {

    @Test
    public void ordinalTestIfInCorrectOrder(){
        Assert.assertEquals(0, Account.Type.NORMAL.ordinal());
        Assert.assertEquals(1, Account.Type.ADMIN.ordinal());
        Assert.assertEquals(2, Account.Type.DOMAIN_ADMIN.ordinal());
        Assert.assertEquals(3, Account.Type.RESOURCE_DOMAIN_ADMIN.ordinal());
        Assert.assertEquals(4, Account.Type.READ_ONLY_ADMIN.ordinal());
        Assert.assertEquals(5, Account.Type.PROJECT.ordinal());
        Assert.assertEquals(6, Account.Type.UNKNOWN.ordinal());
    }

    @Test
    public void getFromOrdinalValueTestIfAllValuesAreReturned(){
        for (Account.Type accountType: Account.Type.values()) {
            if(accountType != Account.Type.UNKNOWN) {
                Assert.assertEquals(Account.Type.getFromValue(accountType.ordinal()), accountType);
            }
        }
    }

    @Test
    public void getFromValueTestInvalidValue(){
        Assert.assertNull(Account.Type.getFromValue((Integer) null));
        Assert.assertNull(Account.Type.getFromValue(999));
        Assert.assertNull(Account.Type.getFromValue(-1));
        Assert.assertNull(Account.Type.getFromValue(Integer.MAX_VALUE));
        Assert.assertNull(Account.Type.getFromValue(Account.Type.UNKNOWN.ordinal()));
    }

    @Test
    public void getFromParameterTestIsCaseInsensitive() {
        Assert.assertEquals(Account.Type.ADMIN, Account.Type.getFromParameter("admin"));
        Assert.assertEquals(Account.Type.DOMAIN_ADMIN, Account.Type.getFromParameter("Domain_Admin"));
        Assert.assertEquals(Account.Type.PROJECT, Account.Type.getFromParameter("pRoJeCt"));
    }

    @Test
    public void getFromParameterTestReturnsNullWhenNoValueIsGiven() {
        Assert.assertNull(Account.Type.getFromParameter(null));
        Assert.assertNull(Account.Type.getFromParameter(""));
        Assert.assertNull(Account.Type.getFromParameter("   "));
    }

    @Test
    public void getFromParameterTestAcceptsOrdinalsAndNames() {
        for (Account.Type accountType : Account.Type.values()) {
            if (accountType != Account.Type.UNKNOWN) {
                Assert.assertEquals(accountType, Account.Type.getFromParameter(String.valueOf(accountType.ordinal())));
                Assert.assertEquals(accountType, Account.Type.getFromParameter(accountType.name()));
                Assert.assertEquals(accountType, Account.Type.getFromParameter(accountType.name().toLowerCase()));
            }
        }
    }

    @Test
    public void getFromParameterTestThrowsForInvalidValues() {
        String[] invalidValues = {"foo", "1.0", "domain-admin", "-1", "6", "7", "99999999999", "2147483648",
                "unknown", "UNKNOWN", " 1"};
        for (String invalidValue : invalidValues) {
            try {
                Account.Type.getFromParameter(invalidValue);
                Assert.fail("Expected an InvalidParameterValueException for [" + invalidValue + "]");
            } catch (InvalidParameterValueException e) {
                Assert.assertTrue(e.getMessage().contains("[" + invalidValue + "]"));
            }
        }
    }

    @Test
    public void getFromParameterTestErrorMessageListsTheValidValues() {
        try {
            Account.Type.getFromParameter("foo");
            Assert.fail("Expected an InvalidParameterValueException");
        } catch (InvalidParameterValueException e) {
            Assert.assertEquals("Invalid value [foo] for parameter [accounttype]. Valid values are: 0 or NORMAL, 1 or ADMIN, "
                    + "2 or DOMAIN_ADMIN, 3 or RESOURCE_DOMAIN_ADMIN, 4 or READ_ONLY_ADMIN, 5 or PROJECT.", e.getMessage());
        }
    }

    @Test
    public void stateToStringTestAllValues(){
        Assert.assertEquals("enabled", Account.State.ENABLED.toString());
        Assert.assertEquals("disabled", Account.State.DISABLED.toString());
        Assert.assertEquals("locked", Account.State.LOCKED.toString());
    }
}
