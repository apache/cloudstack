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

package com.cloud.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Test;

public class StringUtilsTest {

    @Test
    public void testGetPreferredCharset() {
        final boolean ifUtf8Supported = StringUtils.isUtf8Supported();
        if (ifUtf8Supported) {
            assertEquals(StringUtils.getPreferredCharset(), Charset.forName("UTF-8"));
        } else {
            assertNotEquals(StringUtils.getPreferredCharset(), Charset.forName("UTF-8"));
        }
    }

    @Test
    public void testGetDefaultCharset() {
        // Is this test irrelevant? Is wrapping the Charset.defaultCharset() too much?
        // This test was added in order to cover the new StringUtils.getDefaultCharset().
        // One cannot be sure that StringUtils.getPreferredCharset() will always be
        // equals to Charset.defaultCharset()
        assertEquals(StringUtils.getDefaultCharset(), Charset.defaultCharset());
    }

    @Test
    public void testCleanPasswordFromJsonObjectAtEnd() {
        final String input = "{\"foo\":\"bar\",\"password\":\"test\"}";
        //TODO: It would be nice to clean up the regex in question to not
        //have to return the trailing comma in the expected string below
        final String expected = "{\"foo\":\"bar\",}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromJsonObjectInMiddle() {
        final String input = "{\"foo\":\"bar\",\"password\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"foo\":\"bar\",\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromJsonObjectAlone() {
        final String input = "{\"password\":\"test\"}";
        final String expected = "{}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromJsonObjectAtStart() {
        final String input = "{\"password\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromJsonObjectWithMultiplePasswords() {
        final String input = "{\"description\":\"foo\"}],\"password\":\"bar\",\"nic\":[{\"password\":\"bar2\",\"id\":\"1\"}]}";
        final String expected = "{\"description\":\"foo\"}],\"nic\":[{\"id\":\"1\"}]}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromRequestString() {
        final String input = "username=foo&password=bar&url=foobar";
        final String expected = "username=foo&url=foobar";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromEncodedRequestString() {
        final String input = "name=SS1&provider=SMB&zoneid=5a60af2b-3025-4f2a-9ecc-8e33bf2b94e3&url=cifs%3A%2F%2F10.102.192.150%2FSMB-Share%2Fsowmya%2Fsecondary%3Fuser%3Dsowmya%26password%3DXXXXX%40123%26domain%3DBLR";
        final String expected = "name=SS1&provider=SMB&zoneid=5a60af2b-3025-4f2a-9ecc-8e33bf2b94e3&url=cifs%3A%2F%2F10.102.192.150%2FSMB-Share%2Fsowmya%2Fsecondary%3Fuser%3Dsowmya%26domain%3DBLR";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromRequestStringWithMultiplePasswords() {
        final String input = "username=foo&password=bar&url=foobar&password=bar2&test=4";
        final String expected = "username=foo&url=foobar&test=4";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromRequestStringMatchedAtEndSingleQuote() {
        final String input = "'username=foo&password=bar'";
        final String expected = "'username=foo'";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromRequestStringMatchedAtEndDoubleQuote() {
        final String input = "\"username=foo&password=bar\"";
        final String expected = "\"username=foo\"";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanPasswordFromRequestStringMatchedAtMiddleDoubleQuote() {
        final String input = "\"username=foo&password=bar&goo=sdf\"";
        final String expected = "\"username=foo&goo=sdf\"";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromJsonObjectAtEnd() {
        final String input = "{\"foo\":\"bar\",\"secretkey\":\"test\"}";
        // TODO: It would be nice to clean up the regex in question to not
        // have to return the trailing comma in the expected string below
        final String expected = "{\"foo\":\"bar\",}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromJsonObjectInMiddle() {
        final String input = "{\"foo\":\"bar\",\"secretkey\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"foo\":\"bar\",\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromJsonObjectAlone() {
        final String input = "{\"secretkey\":\"test\"}";
        final String expected = "{}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromJsonObjectAtStart() {
        final String input = "{\"secretkey\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromJsonObjectWithMultiplePasswords() {
        final String input = "{\"description\":\"foo\"}],\"secretkey\":\"bar\",\"nic\":[{\"secretkey\":\"bar2\",\"id\":\"1\"}]}";
        final String expected = "{\"description\":\"foo\"}],\"nic\":[{\"id\":\"1\"}]}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromJsonObjectAtEnd() {
        final String input = "{\"foo\":\"bar\",\"accesskey\":\"test\"}";
        // TODO: It would be nice to clean up the regex in question to not
        // have to return the trailing comma in the expected string below
        final String expected = "{\"foo\":\"bar\",}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromJsonObjectInMiddle() {
        final String input = "{\"foo\":\"bar\",\"accesskey\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"foo\":\"bar\",\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromJsonObjectAlone() {
        final String input = "{\"accesskey\":\"test\"}";
        final String expected = "{}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromJsonObjectAtStart() {
        final String input = "{\"accesskey\":\"test\",\"test\":\"blah\"}";
        final String expected = "{\"test\":\"blah\"}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromJsonObjectWithMultiplePasswords() {
        final String input = "{\"description\":\"foo\"}],\"accesskey\":\"bar\",\"nic\":[{\"accesskey\":\"bar2\",\"id\":\"1\"}]}";
        final String expected = "{\"description\":\"foo\"}],\"nic\":[{\"id\":\"1\"}]}";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanAccesskeyFromRequestString() {
        final String input = "username=foo&accesskey=bar&url=foobar";
        final String expected = "username=foo&url=foobar";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSecretkeyFromRequestString() {
        final String input = "username=foo&secretkey=bar&url=foobar";
        final String expected = "username=foo&url=foobar";
        final String result = StringUtils.cleanString(input);
        assertEquals(result, expected);
    }

    @Test
    public void testCleanSessionkeyFromAccessLogString() {
        final String input = "GET /client/api/?managementserverid=cad7010f-216f-48cb-af11-280588863c4e&command=readyForShutdown&response=json&sessionkey=-FrgnKy6pj-JB4BI2sXqo HTTP/1.1\" 200 180 \"-\" \"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15 Ddg/18.5";
        final String expected = "GET /client/api/?managementserverid=cad7010f-216f-48cb-af11-280588863c4e&command=readyForShutdown&response=json& HTTP/1.1\" 200 180 \"-\" \"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15 Ddg/18.5";
        final String result = StringUtils.cleanString(input);
        assertEquals(expected, result);
    }
    @Test
    public void testCleanSessionkeyFromRequestJsonString() {
        final String input = "{id=64b5e71d-2ae8-11ef-9466-1e00c400042b, showicon=true, command=listUsers, response=json, sessionkey=lXfAicKQXPBzt7KjLx6DwVfcOuA}";
        final String expected = "{id=64b5e71d-2ae8-11ef-9466-1e00c400042b, showicon=true, command=listUsers, response=json, }";
        final String result = StringUtils.cleanString(input);
        assertEquals(expected, result);
    }

    @Test
    public void testCleanRequestCredentialsFromAccessLogUri() {
        for (String name : new String[] {"signature", "Signature", "token", "secretcode", "codefor2fa",
                "privatekey", "bindpass", "truststorepass"}) {
            String uri = "/client/api?apiKey=API_KEY_ID&command=listZones&" + name + "=SECRET_SENTINEL%2B%3D&response=json";
            assertEquals(name, "/client/api?apiKey=API_KEY_ID&command=listZones&response=json", StringUtils.cleanString(uri));
        }
        assertEquals("/client/api?command=listZones&response=json&",
                StringUtils.cleanString("/client/api?command=listZones&response=json&SessionKey=SESSION_SENTINEL"));
    }

    @Test
    public void testCleanRequestCredentialsDoesNotRemoveSimilarParameters() {
        String uri = "/client/api?command=listZones&signatureversion=3&expires=2026-12-15T10%3A00%3A00Z&tokenurl=https%3A%2F%2Fidp&response=json";
        assertEquals(uri, StringUtils.cleanString(uri));
    }

    @Test
    public void testCleanRequestCredentialsFromEncodedNestedUrl() {
        assertEquals("command=registerTemplate&url=https%3A%2F%2Ffiles.example.test%2Fimage%3F%26version%3D1",
                StringUtils.cleanString("command=registerTemplate&url=https%3A%2F%2Ffiles.example.test%2Fimage%3Ftoken%3DTOKEN_SENTINEL%26version%3D1"));
    }

    @Test
    public void testCleanRequestCredentialsFromJsonString() {
        String json = "{\"command\":\"validateUserTwoFactorAuthenticationCode\",\"codefor2fa\":\"123456\",\"signature\":\"SIG\","
                + "\"token\":\"TOK\",\"secretcode\":\"CODE\",\"sessionkey\":\"KEY\",\"id\":\"user-1\"}";
        assertEquals("{\"command\":\"validateUserTwoFactorAuthenticationCode\",\"id\":\"user-1\"}", StringUtils.cleanString(json));
    }

    @Test
    public void testCleanPasswordFromUrlUserInfo() {
        assertEquals("rbd://cloudstack:******@mon1.example.test:6789/cloudstack",
                StringUtils.cleanString("rbd://cloudstack:AQBfake%2Bkey%2FForUnitTests%3D%3D@mon1.example.test:6789/cloudstack"));
        assertEquals("command=createStoragePool&url=rbd%3A%2F%2Fcloudstack%3A******%40mon1.example.test%2Fcloudstack&response=json",
                StringUtils.cleanString("command=createStoragePool&url=rbd%3A%2F%2Fcloudstack%3AAQBfake%252Bkey%252FForUnitTests%253D%253D"
                        + "%40mon1.example.test%2Fcloudstack&response=json"));
        assertEquals("Storage pool url [vi://administrator%40vsphere.local:******@vcenter/dc/cluster] is invalid",
                StringUtils.cleanString("Storage pool url [vi://administrator%40vsphere.local:VC_SECRET@vcenter/dc/cluster] is invalid"));
    }

    @Test
    public void testCleanPasswordFromUrlUserInfoWithAtSignInUserName() {
        assertEquals("Storage pool url [vi://administrator@vsphere.local:******@vcenter/dc/cluster] is invalid",
                StringUtils.cleanString("Storage pool url [vi://administrator@vsphere.local:VC_SECRET@vcenter/dc/cluster] is invalid"));
        assertEquals("command=createStoragePool&url=vi%3A%2F%2Fadministrator%40vsphere.local%3A******%40vcenter%2Fdc&response=json",
                StringUtils.cleanString("command=createStoragePool&url=vi%3A%2F%2Fadministrator%40vsphere.local%3AVC_SECRET%40vcenter%2Fdc&response=json"));
    }

    @Test
    public void testCleanSignatureKeepsFollowingFieldsOfAParameterMap() {
        assertEquals("{command=listZones, , response=json}",
                StringUtils.cleanString("{command=listZones, signature=SECRET_SENTINEL, response=json}"));
        assertEquals("command=listZones  response=json",
                StringUtils.cleanString("command=listZones signature=SECRET_SENTINEL response=json"));
    }

    @Test
    public void testCleanUrlUserInfoKeepsUrlsWithoutPassword() {
        for (String url : new String[] {"rbd://mon1.example.test/cloudstack", "nfs://10.0.0.1/export/primary",
                "https://user@example.test/path", "http://host.example.test:8080/path?a=b", "PreSetup://localhost/datastore"}) {
            assertEquals(url, StringUtils.cleanString(url));
        }
    }

    @Test
    public void listToCsvTags() {
        assertEquals("a,b,c", StringUtils.listToCsvTags(Arrays.asList("a","b", "c")));
        assertEquals("", StringUtils.listToCsvTags(new ArrayList<String>()));
    }

    @Test
    public void testToCSVList() {
        String input = "one,two,three,four,five,six,seven,eight,nine,ten";
        String output = StringUtils.toCSVList(Arrays.asList(input.split(",")));
        assertTrue(input.equals(output));
    }

    @Test
    public void testGetKeyValuePairWithSeparator() {
        String key = "ssh";
        String value = "ABCD==";
        String kp = String.format("%s=%s", key, value);
        Pair<String, String> output = StringUtils.getKeyValuePairWithSeparator(kp, "=");
        assertEquals(key, output.first());
        assertEquals(value, output.second());
    }

    @Test
    public void testCleanSensitiveDetailsAtEndOfQuery() {
        for (String index : new String[] {"[1]", "%5B1%5D"}) {
            for (String key : new String[] {"password", "Password", "accesskey", "secretkey"}) {
                String query = "command=addImageStore&name=store-1"
                        + "&details[2].key=bucket&details[2].value=archive"
                        + "&details" + index + ".value=SECRET_SENTINEL&details" + index + ".key=" + key;
                assertEquals("Terminal descriptor " + key + " at " + index,
                        "command=addImageStore&name=store-1&details[2].key=bucket&details[2].value=archive&",
                        StringUtils.cleanString(query));
            }
        }
    }

    @Test
    public void testCleanDetailsDoesNotTreatSensitiveKeyPrefixesAsCredentials() {
        for (String key : new String[] {"secretkeyname", "accesskeyid", "passwordenabled", "bucket"}) {
            String query = "command=addImageStore&details[1].value=retained-value&details[1].key=" + key;
            assertEquals(query, StringUtils.cleanString(query));
        }
    }

    @Test
    public void testCleanSensitiveDetailsAtEndOfEncodedQuery() {
        String query = "command%3DaddImageStore%26name%3Dstore-1"
                + "%26details%5B1%5D.value%3DSECRET_SENTINEL%26details%5B1%5D.key%3Dsecretkey";
        assertEquals("command%3DaddImageStore%26name%3Dstore-1&", StringUtils.cleanString(query));
    }

    @Test
    public void testCleanSignatureFromJsonObject() {
        assertEquals("{\"command\":\"deployVirtualMachine\",\"response\":\"json\"}",
                StringUtils.cleanString("{\"command\":\"deployVirtualMachine\",\"signature\":\"SECRET_SENTINEL\",\"response\":\"json\"}"));
    }

    @Test
    public void testCleanCredentialsFromJsonEscapedInJsonString() {
        String job = "AsyncJob {\"cmdInfo\":\"{\\\"command\\\":\\\"createUser\\\",\\\"signature\\\":\\\"SECRET_SIG\\\","
                + "\\\"password\\\":\\\"SECRET_PW\\\",\\\"secretkey\\\":\\\"SECRET_KEY\\\",\\\"response\\\":\\\"json\\\"}\"}";
        String result = StringUtils.cleanString(job);
        assertFalse(result, result.contains("SECRET"));
        assertTrue(result, result.contains("\\\"command\\\":\\\"createUser\\\","));
        assertTrue(result, result.contains("\\\"response\\\":\\\"json\\\""));
    }

    @Test
    public void testMaskBootArgSecrets() {
        String bootArgs = " template=domP name=r-4-VM baremetalnotificationsecuritykey=SECRET_KEY baremetalnotificationapikey=API_KEY host=10.0.0.1 port=8080";
        String expected = " template=domP name=r-4-VM baremetalnotificationsecuritykey=****** baremetalnotificationapikey=****** host=10.0.0.1 port=8080";
        assertEquals(expected, StringUtils.maskBootArgSecrets(bootArgs));
        assertEquals(expected, StringUtils.cleanString(bootArgs));
    }

    @Test
    public void testMaskBootArgSecretsInJsonCommand() {
        assertEquals("{\"bootArgs\":\" baremetalnotificationsecuritykey=****** baremetalnotificationapikey=******\",\"os\":\"Debian\"}",
                StringUtils.maskBootArgSecrets("{\"bootArgs\":\" baremetalnotificationsecuritykey=SECRET_KEY baremetalnotificationapikey=API_KEY\",\"os\":\"Debian\"}"));
    }

    private static final String CEPH_KEY = "AQBfake+key/ForUnitTests0000000000000000==";

    @Test
    public void testMaskCephKeyInRbdUri() {
        String uri = "rbd:cloudstack/vol-1:mon_host=10.0.0.1\\:6789:auth_client_required=cephx:id=cloudstack:key=" + CEPH_KEY
                + ":rbd_default_format=2:client_mount_timeout=30";
        assertEquals("rbd:cloudstack/vol-1:mon_host=10.0.0.1\\:6789:auth_client_required=cephx:id=cloudstack:key=******"
                + ":rbd_default_format=2:client_mount_timeout=30", StringUtils.maskCephKey(uri));
    }

    @Test
    public void testMaskCephKeyWithSpaceInMonHosts() {
        assertEquals("rbd:cloudstack/vol-1:mon_host=10.0.0.1\\; 10.0.0.2:id=cloudstack:key=******:rbd_default_format=2",
                StringUtils.maskCephKey("rbd:cloudstack/vol-1:mon_host=10.0.0.1\\; 10.0.0.2:id=cloudstack:key=" + CEPH_KEY + ":rbd_default_format=2"));
    }

    @Test
    public void testMaskCephKeyInQemuImgError() {
        String error = "qemu-img: rbd:cloudstack/vol-1:id=cloudstack:key=" + CEPH_KEY + ": error rbd create: Permission denied"
                + " qemu-img: Could not open 'rbd:cloudstack/vol-2:id=cloudstack:key=" + CEPH_KEY + "': No such file";
        assertEquals("qemu-img: rbd:cloudstack/vol-1:id=cloudstack:key=******: error rbd create: Permission denied"
                + " qemu-img: Could not open 'rbd:cloudstack/vol-2:id=cloudstack:key=******': No such file", StringUtils.maskCephKey(error));
    }

    @Test
    public void testMaskCephKeyInImageOptsAndRbdCli() {
        assertEquals("driver=qcow2,file.filename=rbd:cloudstack/vol-1:id=cloudstack:key=******",
                StringUtils.maskCephKey("driver=qcow2,file.filename=rbd:cloudstack/vol-1:id=cloudstack:key=" + CEPH_KEY));
        assertEquals("rbd du cloudstack/vol-1@snap --format json --id cloudstack --key ****** 2>/dev/null",
                StringUtils.maskCephKey("rbd du cloudstack/vol-1@snap --format json --id cloudstack --key " + CEPH_KEY + " 2>/dev/null"));
        assertEquals("rbd ls --key=******", StringUtils.maskCephKey("rbd ls --key=" + CEPH_KEY));
    }

    @Test
    public void testMaskCephKeyLeavesOtherTextAlone() {
        String text = "qemu-img convert -O raw /mnt/secondary/template.qcow2 /var/lib/libvirt/images/vol-1 --key-file /tmp/k";
        assertEquals(text, StringUtils.maskCephKey(text));
        assertNull(StringUtils.maskCephKey(null));
    }

    @Test
    public void testMaskCephKeyLeavesKeysOutsideRbdUrisAlone() {
        String text = "ovs-vsctl set interface t1 options:key=1234 options:remote_ip=10.0.0.2";
        assertEquals(text, StringUtils.maskCephKey(text));
        String tunnel = "ovstunnel create_tunnel --bridge br0 --remote_ip 10.0.0.2 --key 1234 failed";
        assertEquals(tunnel, StringUtils.maskCephKey(tunnel));
    }

    @Test
    public void testToNullSafeString() {
        assertEquals("null", StringUtils.toNullSafeString(null));
        assertEquals("value", StringUtils.toNullSafeString("value"));
        assertEquals("", StringUtils.toNullSafeString(""));
    }

    @Test
    public void testCleanStringRemovesSignature() {
        String query = "apiKey=abc&command=listZones&response=json&signatureVersion=3&signature=Zm9vYmFy%2B%3D";
        assertEquals("apiKey=abc&command=listZones&response=json&signatureVersion=3", StringUtils.cleanString(query));
    }

    @Test
    public void testCleanStringMasksUrlUserInfoPassword() {
        assertEquals("command=createStoragePool&url=rbd://cloudstack:******@10.0.0.1/pool",
                StringUtils.cleanString("command=createStoragePool&url=rbd://cloudstack:" + CEPH_KEY + "@10.0.0.1/pool"));
        assertEquals("command=createStoragePool&url=rbd%3A%2F%2Fcloudstack%3A******%4010.0.0.1%2Fpool",
                StringUtils.cleanString("command=createStoragePool&url=rbd%3A%2F%2Fcloudstack%3AAQDk%2Bk%2Fx%3D%3D%4010.0.0.1%2Fpool"));
        assertEquals("url=rbd%3a%2f%2fcloudstack%3a******%4010.0.0.1%2fpool",
                StringUtils.cleanString("url=rbd%3a%2f%2fcloudstack%3aAQDk%2bk%2fx%3d%3d%4010.0.0.1%2fpool"));
    }

    @Test
    public void testMaskUrlUserInfoPasswordLeavesOtherUrlsAlone() {
        String text = "nfs://10.0.0.1/export, http://host:8080/path and user@host";
        assertEquals(text, StringUtils.maskUrlUserInfoPassword(text));
        assertEquals("https://admin@host/x", StringUtils.maskUrlUserInfoPassword("https://admin@host/x"));
        assertNull(StringUtils.maskUrlUserInfoPassword(null));
    }
}
