# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
""" Tests for per-bucket credentials on real Ceph RGW object stores

The gateways are started with setup/dev/ceph-rgw.sh and their addresses are in the "ceph_rgw"
entry of the Marvin test data. The tests of a gateway that is not running are skipped.
"""

# Import Local Modules
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.lib.base import (Account,
                             Bucket,
                             Configurations,
                             Domain,
                             ObjectStoragePool,
                             Project)
from marvin.cloudstackAPI import createAccount, updateAccount
from nose.plugins.attrib import attr

# Import System Modules
import contextlib
import http.client
import json
import socket
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlencode, urlparse

import boto3
import requests
from botocore.auth import S3SigV4Auth
from botocore.awsrequest import AWSRequest
from botocore.config import Config
from botocore.credentials import Credentials
from botocore.exceptions import ClientError

PER_BUCKET_CREDENTIALS = "object.storage.per.bucket.credentials"
ACCOUNT_SETTING = "allow.public.user.templates"
REGION = "us-east-1"
NO_PERMISSION = "does not have permission to operate with provided resource"


class GatewayProxy:
    """Passes requests on to a gateway unchanged, and fails or delays the ones a test picks.

    Each proxy has its own address, so one gateway can be added as several object stores.
    """

    def __init__(self, url):
        backend = urlparse(url)
        self.faults = []
        with socket.create_connection((backend.hostname, backend.port), timeout=5) as connection:
            address = connection.getsockname()[0]
        proxy = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *args):
                pass

            def forward(self):
                body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
                for matches, status, delay in list(proxy.faults):
                    if matches(self.command, self.path, body.decode("utf-8", "replace")):
                        time.sleep(delay)
                        if status:
                            self.reply(status, [("Content-Type", "application/json")], b'{"Code":"InjectedFault"}')
                            return
                connection = http.client.HTTPConnection(backend.hostname, backend.port, timeout=60)
                connection.putrequest(self.command, self.path, skip_host=True, skip_accept_encoding=True)
                for name, value in self.headers.items():
                    if name.lower() not in ("connection", "expect"):
                        connection.putheader(name, value)
                connection.endheaders(body or None)
                response = connection.getresponse()
                self.reply(response.status, response.getheaders(), response.read())
                connection.close()

            def reply(self, status, headers, body):
                length = str(len(body))
                self.send_response_only(status)
                for name, value in headers:
                    if name.lower() == "content-length":
                        length = value if self.command == "HEAD" else length
                    elif name.lower() not in ("connection", "transfer-encoding"):
                        self.send_header(name, value)
                if status != 204:
                    self.send_header("Content-Length", length)
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(body)

            do_GET = do_PUT = do_POST = do_DELETE = do_HEAD = forward

        self.server = ThreadingHTTPServer((address, 0), Handler)
        self.server.daemon_threads = True
        self.url = "http://%s:%d" % (address, self.server.server_port)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    @contextlib.contextmanager
    def fault(self, matches, status=503, delay=0):
        entry = (matches, status, delay)
        self.faults.append(entry)
        try:
            yield
        finally:
            self.faults.remove(entry)

    def stop(self):
        self.server.shutdown()
        self.server.server_close()


def any_request(method, path, body):
    return True


def iam_action(name):
    """An IAM call carries its action in the form it posts"""
    return lambda method, path, body: method == "POST" and "Action=%s&" % name in body + "&"


def admin_request(verb, resource):
    return lambda method, path, body: method == verb and urlparse(path).path == "/admin/" + resource


def policy_request(verb):
    return lambda method, path, body: method == verb and "policy" in urlparse(path).query


class CephObjectStoreTestCase(cloudstackTestCase):
    """What the tests of every Ceph release share"""

    release = None

    @classmethod
    def setUpClass(cls):
        cls._cleanup = []
        testClient = cls.getClsTestClient()
        cls.apiclient = testClient.getApiClient()
        cls.services = testClient.getParsedTestDataConfig()
        cls.ceph = cls.services["configurableData"]["ceph_rgw"]
        cls.proxies = []
        cls.proxy, cls.store = cls.add_store(cls.release, cls._cleanup)

    @classmethod
    def tearDownClass(cls):
        try:
            super(CephObjectStoreTestCase, cls).tearDownClass()
        finally:
            for proxy in cls.proxies:
                proxy.stop()

    def setUp(self):
        self.dbclient = self.testClient.getDbConnection()
        self.cleanup = []

    @classmethod
    def add_store(cls, release, cleanup):
        """Add the gateway as an object store, under an address no other store has"""
        try:
            proxy = GatewayProxy(cls.ceph[release])
        except OSError:
            raise unittest.SkipTest("Ceph %s is not running on %s, skipping" % (release, cls.ceph[release]))
        cls.proxies.append(proxy)
        store = ObjectStoragePool.create(cls.apiclient, "ceph-%s-%s" % (release, uuid.uuid4().hex[:6]), proxy.url, "Ceph",
                                         {"details": [{"key": "accesskey", "value": cls.ceph["accesskey"]},
                                                      {"key": "secretkey", "value": cls.ceph["secretkey"]}]})
        store.url = proxy.url
        cleanup.append(store)
        return proxy, store

    # CloudStack side

    def create_account(self, **kwargs):
        account = Account.create(self.apiclient, self.services["account"], **kwargs)
        self.cleanup.append(account)
        return account

    def create_bucket(self, account=None, store=None, apiclient=None, name=None, **kwargs):
        if account is not None:
            kwargs.update(account=account.name, domainid=account.domainid)
        bucket = Bucket.create(apiclient or self.apiclient, name or "pbc-" + uuid.uuid4().hex[:12],
                               (store or self.store).id, quota=1, **kwargs)
        self.cleanup.append(bucket)
        return self.read_bucket(bucket)

    def read_bucket(self, bucket):
        """The bucket as it is now"""
        return Bucket(Bucket.list(self.apiclient, id=bucket.id, listall=True)[0].__dict__)

    def delete_bucket(self, bucket):
        bucket.delete(self.apiclient)
        self.cleanup = [item for item in self.cleanup if getattr(item, "id", None) != bucket.id]

    @contextlib.contextmanager
    def shared_credentials(self):
        """Accounts that use a store for the first time are set up with one key for all buckets"""
        Configurations.update(self.apiclient, PER_BUCKET_CREDENTIALS, "false")
        try:
            yield
        finally:
            Configurations.update(self.apiclient, PER_BUCKET_CREDENTIALS, "true")

    def assertRefused(self, reason, call, *args, **kwargs):
        with self.assertRaises(Exception) as context:
            call(*args, **kwargs)
        self.assertIn(reason, str(context.exception))

    # S3 side

    def s3(self, key, store=None):
        """An S3 client for a bucket's or a key slot's key pair"""
        secret = getattr(key, "usersecretkey", None) or getattr(key, "secretkey", None)
        return boto3.client("s3", endpoint_url=(store or self.store).url, region_name=REGION,
                            aws_access_key_id=key.accesskey, aws_secret_access_key=secret,
                            config=Config(s3={"addressing_style": "path"}, retries={"max_attempts": 1},
                                          request_checksum_calculation="when_required",
                                          response_checksum_validation="when_required"))

    def s3_result(self, call, **kwargs):
        try:
            call(**kwargs)
            return "OK"
        except ClientError as e:
            return e.response["Error"]["Code"]

    def upload(self, client, bucket, key="file", body=b"content"):
        client.put_object(Bucket=bucket.name, Key=key, Body=body)

    def download(self, client, bucket, key="file"):
        return client.get_object(Bucket=bucket.name, Key=key)["Body"].read()

    def assertFullAccess(self, client, bucket):
        """The key can list, write, read and delete in the bucket"""
        name = "access-" + uuid.uuid4().hex[:6]
        self.upload(client, bucket, name, name.encode())
        self.assertEqual(name.encode(), self.download(client, bucket, name))
        listed = [item["Key"] for item in client.list_objects_v2(Bucket=bucket.name)["Contents"]]
        self.assertIn(name, listed)
        client.delete_object(Bucket=bucket.name, Key=name)
        self.assertEqual("NoSuchKey", self.s3_result(client.get_object, Bucket=bucket.name, Key=name))

    def assertNoAccess(self, client, bucket, key="file"):
        for call, kwargs in ((client.list_objects_v2, {}),
                             (client.get_object, {"Key": key}),
                             (client.put_object, {"Key": key, "Body": b"changed"}),
                             (client.delete_object, {"Key": key}),
                             (client.get_bucket_policy, {}),
                             (client.delete_bucket, {})):
            self.assertEqual("AccessDenied", self.s3_result(call, Bucket=bucket.name, **kwargs), call.__name__)

    def assertKeyStopped(self, client, bucket):
        self.assertEqual("InvalidAccessKeyId", self.s3_result(client.list_objects_v2, Bucket=bucket.name))

    def anonymous(self, method, bucket, key="", store=None, **kwargs):
        return requests.request(method, "%s/%s/%s" % ((store or self.store).url, bucket.name, key), timeout=30, **kwargs).status_code

    def assertPublic(self, bucket, key="file"):
        """Anyone can list and read, and only the bucket's key can write"""
        self.assertEqual(200, self.anonymous("GET", bucket))
        self.assertEqual(200, self.anonymous("GET", bucket, key))
        self.assertEqual(403, self.anonymous("PUT", bucket, key, data=b"changed"))
        self.assertEqual(403, self.anonymous("DELETE", bucket, key))

    def assertPrivate(self, bucket, key="file"):
        for method in ("GET", "PUT", "DELETE"):
            self.assertEqual(403, self.anonymous(method, bucket, key))
        self.assertEqual(403, self.anonymous("GET", bucket))

    # Ceph side

    def rgw_admin(self, method, resource, **params):
        """Ask the gateway itself, with the credential the object store was added with"""
        request = AWSRequest(method, "%s/admin/%s?%s" % (self.ceph[self.release], resource, urlencode(sorted(params.items()))))
        S3SigV4Auth(Credentials(self.ceph["accesskey"], self.ceph["secretkey"]), "s3", REGION).add_auth(request)
        response = requests.request(method, request.url, headers=dict(request.headers), timeout=30)
        response.raise_for_status()
        return response.json() if response.content else None

    def assertForeignUserIsLeftAlone(self):
        """An account whose id is the name of a Ceph user CloudStack did not create gets none of its keys"""
        uid = "other-" + uuid.uuid4().hex[:12]
        self.rgw_admin("PUT", "user", uid=uid, **{"display-name": uid})
        try:
            before = self.rgw_admin("GET", "user", uid=uid)
            cmd = createAccount.createAccountCmd()
            cmd.accountid = uid
            cmd.accounttype = 0
            for field in ("email", "firstname", "lastname", "password"):
                setattr(cmd, field, self.services["account"][field])
            cmd.username = cmd.account = uid
            account = Account(self.apiclient.createAccount(cmd).__dict__)
            self.cleanup.append(account)

            self.assertRaises(Exception, self.create_bucket, account)
            self.assertRaises(Exception, Bucket.migrate_account, self.apiclient, account.id, self.store.id)
            listed = str(Account.list(self.apiclient, id=account.id, listall=True)[0].__dict__)
            for key in before["keys"]:
                self.assertNotIn(key["access_key"], listed)
                self.assertNotIn(key["secret_key"], listed)
            self.assertEqual(before, self.rgw_admin("GET", "user", uid=uid))
        finally:
            self.rgw_admin("DELETE", "user", uid=uid, **{"purge-data": "true"})

    def gateway_users(self):
        return set(self.rgw_admin("GET", "metadata/user"))

    def gateway_buckets(self):
        return set(self.rgw_admin("GET", "bucket"))


class PerBucketCredentialScenarios:
    """The tests that run on every Ceph release with RGW accounts"""

    # A new account

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_01_each_bucket_has_its_own_key(self):
        """A new account's buckets each get a key that opens that bucket only"""
        account = self.create_account()
        first, second = self.create_bucket(account), self.create_bucket(account)

        for bucket in (first, second):
            self.assertEqual("bucket", bucket.credentialscope)
            self.assertEqual([(1, "Active")], [(key.keyslot, key.state) for key in bucket.keys])
            self.assertEqual(bucket.accesskey, bucket.keys[0].accesskey)
            self.upload(self.s3(bucket), bucket)
            self.assertFullAccess(self.s3(bucket), bucket)
        self.assertNotEqual(first.accesskey, second.accesskey)

        self.assertNoAccess(self.s3(first), second)
        self.assertNoAccess(self.s3(second), first)
        self.assertEqual("AccessDenied", self.s3_result(self.s3(first).create_bucket, Bucket="pbc-" + uuid.uuid4().hex[:12]))

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_02_account_name_with_spaces(self):
        """An account whose name has spaces is set up like any other"""
        account = self.create_account(account="Jane Citizen " + uuid.uuid4().hex[:6])
        bucket = self.create_bucket(account)
        self.assertEqual("bucket", bucket.credentialscope)
        self.assertFullAccess(self.s3(bucket), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_03_project_bucket(self):
        """A project's bucket has its own key, which is separate from its owner's buckets"""
        account = self.create_account()
        project = Project.create(self.apiclient, self.services["project"], account=account.name, domainid=account.domainid)
        self.cleanup.append(project)
        project_bucket = self.create_bucket(projectid=project.id)
        own_bucket = self.create_bucket(account)

        self.assertEqual("bucket", project_bucket.credentialscope)
        self.assertFullAccess(self.s3(project_bucket), project_bucket)
        self.assertNoAccess(self.s3(project_bucket), own_bucket)
        self.assertNoAccess(self.s3(own_bucket), project_bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_04_account_settings_are_kept(self):
        """The account's settings survive its first bucket, its migration and a key rotation"""
        def set_up():
            account = self.create_account()
            Configurations.update(self.apiclient, ACCOUNT_SETTING, "false", accountid=account.id)
            return account

        def assert_kept(account):
            setting = Configurations.list(self.apiclient, name=ACCOUNT_SETTING, accountid=account.id)[0]
            self.assertEqual("false", setting.value)

        account = set_up()
        self.create_bucket(account)
        assert_kept(account)

        account = set_up()
        with self.shared_credentials():
            bucket = self.create_bucket(account)
        assert_kept(account)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        bucket.migrate_credential(self.apiclient)
        assert_kept(account)
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        assert_kept(account)

    # Migration

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_05_migration(self):
        """An account on one shared key is moved to a key per bucket, with its data and keys kept"""
        account = self.create_account()
        with self.shared_credentials():
            first, second = self.create_bucket(account), self.create_bucket(account)
        self.assertEqual(["account", "account"], [first.credentialscope, second.credentialscope])
        self.assertEqual(first.accesskey, second.accesskey)
        shared = self.s3(first)
        for bucket in (first, second):
            self.upload(shared, bucket)

        self.assertRefused("has not been migrated", first.migrate_credential, self.apiclient)
        self.assertRefused("has not been migrated", Bucket.rotate_account_key, self.apiclient, account.id, self.store.id)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        for bucket in (first, second):
            self.assertEqual("account", self.read_bucket(bucket).credentialscope)
            self.assertFullAccess(shared, bucket)

        with self.shared_credentials():
            third = self.create_bucket(account)
        self.assertEqual("bucket", third.credentialscope, "A migrated account's new buckets always have their own key")

        first.migrate_credential(self.apiclient)
        self.assertRefused("already has a dedicated credential", first.migrate_credential, self.apiclient)
        first = self.read_bucket(first)
        self.assertEqual("bucket", first.credentialscope)
        self.assertNotEqual(second.accesskey, first.accesskey)
        own = self.s3(first)
        self.assertEqual(b"content", self.download(own, first), "Data uploaded before the migration")
        self.upload(own, first, body=b"changed")
        self.assertEqual(b"changed", self.download(shared, first), "The shared key works until it is rotated")
        self.assertFullAccess(own, first)
        self.assertNoAccess(own, second)

        self.assertRefused("still use it", Bucket.rotate_account_key, self.apiclient, account.id, self.store.id)
        second.migrate_credential(self.apiclient)
        second = self.read_bucket(second)
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        for bucket in (first, second, third):
            self.assertKeyStopped(shared, bucket)
            self.assertFullAccess(self.s3(bucket), bucket)
        self.assertEqual(b"changed", self.download(self.s3(first), first))

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_06_migration_keeps_the_customers_policy(self):
        """A bucket policy set over S3 stays in force when the bucket gets its own key"""
        account = self.create_account()
        with self.shared_credentials():
            bucket = self.create_bucket(account)
        shared = self.s3(bucket)
        for key in ("shared/file", "file"):
            self.upload(shared, bucket, key)
        shared.put_bucket_policy(Bucket=bucket.name, Policy=json.dumps({
            "Version": "2012-10-17",
            "Statement": [{"Sid": "SharedFolder", "Effect": "Allow", "Principal": "*", "Action": ["s3:GetObject"],
                           "Resource": ["arn:aws:s3:::%s/shared/*" % bucket.name]}]}))

        def assert_kept():
            self.assertEqual(200, self.anonymous("GET", bucket, "shared/file"))
            self.assertEqual(403, self.anonymous("GET", bucket, "file"))

        assert_kept()
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        assert_kept()
        bucket.migrate_credential(self.apiclient)
        assert_kept()
        bucket = self.read_bucket(bucket)
        self.assertFullAccess(self.s3(bucket), bucket)
        statements = json.loads(self.s3(bucket).get_bucket_policy(Bucket=bucket.name)["Policy"])["Statement"]
        self.assertIn("SharedFolder", [statement.get("Sid") for statement in statements])
        bucket.rotate_key(self.apiclient, keyslot=1)
        assert_kept()

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_07_failed_migration_can_be_retried(self):
        """A bucket whose migration fails keeps working on the shared key until a retry succeeds"""
        account = self.create_account()
        with self.shared_credentials():
            bucket = self.create_bucket(account)
        shared = self.s3(bucket)
        self.upload(shared, bucket)
        with self.proxy.fault(admin_request("PUT", "account")), self.proxy.fault(admin_request("POST", "account")):
            self.assertRaises(Exception, Bucket.migrate_account, self.apiclient, account.id, self.store.id)
        self.assertFullAccess(shared, bucket)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)

        users = self.gateway_users()
        for fault in (policy_request("GET"), iam_action("CreateUser"), iam_action("CreateAccessKey"), policy_request("PUT")):
            with self.proxy.fault(fault):
                self.assertRaises(Exception, bucket.migrate_credential, self.apiclient)
            self.assertEqual("account", self.read_bucket(bucket).credentialscope)
            self.assertFullAccess(shared, bucket)
            self.assertEqual(users, self.gateway_users())

        bucket.migrate_credential(self.apiclient)
        bucket = self.read_bucket(bucket)
        self.assertEqual("bucket", bucket.credentialscope)
        self.assertEqual(b"content", self.download(self.s3(bucket), bucket))
        self.assertFullAccess(self.s3(bucket), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_08_migrating_again_repairs_the_account(self):
        """An account whose key was removed from Ceph is repaired by migrating it again"""
        account = self.create_account()
        with self.shared_credentials():
            bucket = self.create_bucket(account)
        shared_key = bucket.accesskey
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        bucket.migrate_credential(self.apiclient)
        bucket = self.read_bucket(bucket)
        self.upload(self.s3(bucket), bucket)

        self.rgw_admin("DELETE", "user", **{"key": "", "uid": account.id, "access-key": shared_key})
        self.assertRaises(Exception, bucket.rotate_key, self.apiclient)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        bucket.rotate_key(self.apiclient)
        bucket = self.read_bucket(bucket)
        self.assertEqual(b"content", self.download(self.s3(bucket), bucket))
        self.assertFullAccess(self.s3(bucket), bucket)

    # Public and private buckets

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_09_public_and_private_buckets(self):
        """A bucket can be created public or private and switched, and its key keeps working"""
        account = self.create_account()
        for policy, other in (("public", "private"), ("private", "public")):
            bucket = self.create_bucket(account, policy=policy)
            client = self.s3(bucket)
            self.upload(client, bucket)
            for current in (policy, other, policy):
                if current != policy or self.read_bucket(bucket).policy != policy:
                    bucket.update(self.apiclient, policy=current)
                self.assertEqual(current, self.read_bucket(bucket).policy)
                (self.assertPublic if current == "public" else self.assertPrivate)(bucket)
                self.assertFullAccess(client, bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_10_public_and_private_across_migration(self):
        """Public and private buckets stay that way through the migration and key rotations"""
        account = self.create_account()
        with self.shared_credentials():
            public, private = self.create_bucket(account, policy="public"), self.create_bucket(account, policy="private")

        def assert_unchanged():
            self.assertPublic(public)
            self.assertPrivate(private)

        for bucket in (public, private):
            self.upload(self.s3(bucket), bucket)
        assert_unchanged()
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        assert_unchanged()
        for bucket in (public, private):
            bucket.migrate_credential(self.apiclient)
        assert_unchanged()
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        for bucket in (public, private):
            bucket.rotate_key(self.apiclient)
            bucket.revoke_key(self.apiclient, keyslot=1)
        assert_unchanged()

        public.update(self.apiclient, policy="private")
        private.update(self.apiclient, policy="public")
        self.assertPrivate(public)
        self.assertPublic(private)
        for bucket in (public, private):
            self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

    # Keys

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_11_rotate_and_revoke(self):
        """Two keys work side by side during a rotation, and a revoked key stops at once"""
        bucket = self.create_bucket(self.create_account())
        first = self.s3(bucket)
        self.upload(first, bucket)

        rotated = bucket.rotate_key(self.apiclient)
        self.assertEqual(2, rotated.keyslot)
        second = self.s3(rotated)
        self.assertEqual(rotated.accesskey, self.read_bucket(bucket).accesskey)
        for client in (first, second):
            self.assertFullAccess(client, bucket)
        self.assertRefused("Both key slots hold active keys", bucket.rotate_key, self.apiclient)

        bucket.revoke_key(self.apiclient, keyslot=1)
        self.assertKeyStopped(first, bucket)
        self.assertEqual(b"content", self.download(second, bucket))
        self.assertRefused("only active key", bucket.revoke_key, self.apiclient, keyslot=2)
        self.assertRefused("holds no active key", bucket.revoke_key, self.apiclient, keyslot=1)
        self.assertFullAccess(second, bucket)

        third = self.s3(bucket.rotate_key(self.apiclient))
        time.sleep(1)  # creation times are kept in whole seconds
        fourth_key = bucket.rotate_key(self.apiclient, keyslot=2)
        self.assertKeyStopped(second, bucket)
        self.assertEqual(fourth_key.accesskey, self.read_bucket(bucket).accesskey)
        for client in (third, self.s3(fourth_key)):
            self.assertFullAccess(client, bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_12_replaced_key_that_cannot_be_removed(self):
        """A key that Ceph fails to remove stays listed, so that it can be revoked later"""
        bucket = self.create_bucket(self.create_account())
        old = self.s3(bucket)
        with self.proxy.fault(iam_action("DeleteAccessKey")):
            self.assertRefused("could not be removed", bucket.rotate_key, self.apiclient, keyslot=1)
        listed = {key.keyslot: (key.accesskey, key.state) for key in self.read_bucket(bucket).keys}
        self.assertEqual((bucket.accesskey, "Active"), listed[2])
        self.assertEqual("Active", listed[1][1])
        self.assertFullAccess(old, bucket)
        self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

        bucket.revoke_key(self.apiclient, keyslot=2)
        self.assertKeyStopped(old, bucket)
        self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_13_one_change_to_a_bucket_at_a_time(self):
        """A second change to a bucket is refused while its key is being rotated"""
        bucket = self.create_bucket(self.create_account())
        results = []
        with self.proxy.fault(iam_action("CreateAccessKey"), status=None, delay=10):
            rotation = threading.Thread(target=lambda: results.append(bucket.rotate_key(self.apiclient)))
            rotation.start()
            time.sleep(2)
            self.assertRefused("Another operation is already running", bucket.rotate_key, self.apiclient)
            rotation.join()
        self.assertEqual(2, results[0].keyslot)
        current = self.read_bucket(bucket)
        self.assertEqual(results[0].accesskey, current.accesskey)
        for key in current.keys:
            self.assertFullAccess(self.s3(key), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_14_account_key_rotation(self):
        """The account key can be rotated again and again, also after a failure"""
        account = self.create_account()
        with self.shared_credentials():
            bucket = self.create_bucket(account)
        shared = self.s3(bucket)
        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        bucket.migrate_credential(self.apiclient)

        with self.proxy.fault(iam_action("DeleteAccessKey")):
            self.assertRefused("may still work", Bucket.rotate_account_key, self.apiclient, account.id, self.store.id)
        self.assertFullAccess(shared, bucket)
        for _ in range(2):
            Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
            self.assertKeyStopped(shared, bucket)
            self.assertEqual(1, len(self.rgw_admin("GET", "user", uid=account.id)["keys"]))
        bucket.rotate_key(self.apiclient)
        bucket = self.read_bucket(bucket)
        self.assertFullAccess(self.s3(bucket), bucket)
        self.assertEqual("bucket", self.create_bucket(account).credentialscope)

    # Who may do what

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_15_permissions(self):
        """Users manage the keys of their own buckets, domain admins those of their domain"""
        domains = []
        for _ in range(2):
            domains.append(Domain.create(self.apiclient, {"name": "pbc-" + uuid.uuid4().hex[:6]}))
            self.cleanup.append(domains[-1])

        def client(account, account_type):
            domain = [domain for domain in domains if domain.id == account.domainid][0]
            return self.testClient.getUserApiClient(account.user[0].username, domain.name, account_type)

        owner, neighbour = [self.create_account(domainid=domains[0].id) for _ in range(2)]
        admin, other_admin = [self.create_account(domainid=domain.id, admin=True) for domain in domains]
        with self.shared_credentials():
            bucket = self.create_bucket(owner)
        as_owner, as_neighbour = client(owner, 0), client(neighbour, 0)
        as_admin, as_other_admin = client(admin, 2), client(other_admin, 2)

        for caller in (as_owner, as_neighbour, as_other_admin):
            self.assertRaises(Exception, Bucket.migrate_account, caller, owner.id, self.store.id)
        self.assertRaises(Exception, bucket.migrate_credential, as_owner)
        Bucket.migrate_account(as_admin, owner.id, self.store.id)
        for caller in (as_neighbour, as_other_admin):
            self.assertRefused(NO_PERMISSION, bucket.migrate_credential, caller)
        self.assertEqual("account", self.read_bucket(bucket).credentialscope)
        bucket.migrate_credential(as_owner)

        for caller in (as_owner, as_neighbour, as_other_admin):
            self.assertRaises(Exception, Bucket.rotate_account_key, caller, owner.id, self.store.id)
        for caller in (as_neighbour, as_other_admin):
            self.assertRefused(NO_PERMISSION, ObjectStoragePool.list, caller, id=self.store.id, accountid=owner.id)
        for caller in (as_owner, as_admin):
            store = ObjectStoragePool.list(caller, id=self.store.id, accountid=owner.id)[0]
            self.assertEqual("bucket", store.accountcredentialscope)
        Bucket.rotate_account_key(as_admin, owner.id, self.store.id)
        for caller in (as_neighbour, as_other_admin):
            self.assertRefused(NO_PERMISSION, Bucket.list, caller, id=bucket.id, listall=True)
            self.assertRefused(NO_PERMISSION, bucket.rotate_key, caller)
            self.assertRefused(NO_PERMISSION, bucket.revoke_key, caller, keyslot=1)
            self.assertRefused(NO_PERMISSION, bucket.update, caller, policy="public")
            self.assertRefused(NO_PERMISSION, bucket.delete, caller)

        self.assertEqual(2, bucket.rotate_key(as_owner).keyslot)
        bucket.revoke_key(as_owner, keyslot=1)
        self.assertEqual(1, bucket.rotate_key(as_admin).keyslot)
        bucket = self.read_bucket(bucket)
        self.assertFullAccess(self.s3(bucket), bucket)
        self.assertPrivate(bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_16_object_store_details_are_reserved(self):
        """The details CloudStack keeps for an object store cannot be read or set through the API"""
        account = self.create_account()
        bucket = self.create_bucket(account)
        store_id = self.dbclient.execute("select id from object_store where uuid = '%s'" % self.store.id)[0][0]
        cmd = updateAccount.updateAccountCmd()
        cmd.id = account.id
        cmd.networkdomain = "one.example.com"
        cmd.accountdetails = [{"contact": "Jane"}]
        self.apiclient.updateAccount(cmd)
        bucket.rotate_key(self.apiclient)

        kept = self.dbclient.execute("select count(*) from account_details d join account a on a.id = d.account_id "
                                     "where a.uuid = '%s' and d.name like 'objectstore-%%'" % account.id)[0][0]
        self.assertGreater(kept, 0)
        as_user = self.testClient.getUserApiClient(account.user[0].username, account.domain, 0)
        for caller in (self.apiclient, as_user):
            self.assertEqual({"contact": "Jane"}, vars(Account.list(caller, id=account.id)[0].accountdetails))

        cmd.networkdomain = "two.example.com"
        for name in ("objectstore-%s-root-accesskey", "OBJECTSTORE-%s-root-accesskey"):
            cmd.accountdetails = [{name % store_id: "changed"}]
            self.assertRefused("cannot be set", self.apiclient.updateAccount, cmd)

        cmd = createAccount.createAccountCmd()
        cmd.username = cmd.firstname = cmd.lastname = "reserved-%s" % uuid.uuid4().hex[:8]
        cmd.password = "password"
        cmd.email = "reserved@example.com"
        cmd.accounttype = 0
        cmd.accountdetails = [{"objectstore-%s-account-id" % store_id: "changed"}]
        self.assertRefused("cannot be set", self.apiclient.createAccount, cmd)

        bucket.rotate_key(self.apiclient, keyslot=1)
        self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

    # Deleting

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_17_delete(self):
        """Deleting a bucket removes its data, its user and its keys from Ceph"""
        account = self.create_account()
        kept = self.create_bucket(account)
        self.upload(self.s3(kept), kept)
        users = self.gateway_users()
        bucket = self.create_bucket(account)
        client = self.s3(bucket)
        self.upload(client, bucket)
        self.assertEqual(1, len(self.gateway_users() - users))

        self.delete_bucket(bucket)
        self.assertFalse(Bucket.list(self.apiclient, id=bucket.id, listall=True))
        self.assertNotIn(bucket.name, self.gateway_buckets())
        self.assertEqual(users, self.gateway_users())
        self.assertKeyStopped(client, kept)
        self.assertEqual(b"content", self.download(self.s3(kept), kept))

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_18_failed_delete_can_be_retried(self):
        """A bucket that Ceph fails to delete stays listed, and deleting it again works"""
        account = self.create_account()
        for fault in (iam_action("DeleteAccessKey"), iam_action("DeleteUser"), admin_request("DELETE", "bucket")):
            users = self.gateway_users()
            bucket = self.create_bucket(account)
            users |= {user for user in self.gateway_users() if user.endswith(account.id)}
            self.upload(self.s3(bucket), bucket)
            with self.proxy.fault(fault):
                self.assertRaises(Exception, bucket.delete, self.apiclient)
            self.assertEqual("Created", self.read_bucket(bucket).state)
            self.assertIn(bucket.name, self.gateway_buckets())
            self.delete_bucket(bucket)
            self.assertNotIn(bucket.name, self.gateway_buckets())
            self.assertEqual(users, self.gateway_users())

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_19_name_taken_by_another_account(self):
        """Deleting a bucket whose name now belongs to another account leaves that one alone"""
        bucket = self.create_bucket(self.create_account())
        self.s3(bucket).delete_bucket(Bucket=bucket.name)
        taken = self.create_bucket(self.create_account(), name=bucket.name)
        self.upload(self.s3(taken), taken)

        self.delete_bucket(bucket)
        self.assertEqual(b"content", self.download(self.s3(taken), taken))
        self.assertFullAccess(self.s3(taken), taken)

    # Failures while creating

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_20_failed_create_leaves_nothing_behind(self):
        """A bucket that could not be created is gone from CloudStack and Ceph, and its name is free"""
        account = self.create_account()
        self.create_bucket(account)
        users = self.gateway_users()
        name = "pbc-" + uuid.uuid4().hex[:12]
        for fault in (iam_action("CreateUser"), iam_action("PutUserPolicy"), iam_action("CreateAccessKey"), policy_request("PUT")):
            with self.proxy.fault(fault):
                self.assertRaises(Exception, self.create_bucket, account, name=name)
            self.assertFalse(Bucket.list(self.apiclient, name=name, listall=True))
            self.assertNotIn(name, self.gateway_buckets())
        self.assertEqual(users, self.gateway_users())
        bucket = self.create_bucket(account, name=name)
        self.assertFullAccess(self.s3(bucket), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_21_outage_while_an_account_is_set_up(self):
        """An account that starts during an outage gets its own keys once Ceph is back"""
        proxy, store = self.add_store(self.release, self.cleanup)
        account = self.create_account()
        for fault in (any_request, admin_request("GET", "account"), admin_request("PUT", "user")):
            with proxy.fault(fault):
                self.assertRaises(Exception, self.create_bucket, account, store=store)
        bucket = self.create_bucket(account, store=store)
        self.assertEqual("bucket", bucket.credentialscope)
        self.assertFullAccess(self.s3(bucket, store), bucket)

    # Several stores

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_22_store_that_does_not_answer(self):
        """Stores that do not answer hold up the list of stores for seconds only"""
        proxy, store = self.add_store(self.release, self.cleanup)
        with proxy.fault(any_request, status=503, delay=60):
            started = time.time()
            listed = ObjectStoragePool.list(self.apiclient, id=store.id)
            self.assertEqual(1, len(listed))
            self.assertLess(time.time() - started, 20)
        self.assertEqual("bucket", self.create_bucket(self.create_account()).credentialscope, "Other stores keep working")

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_23_account_on_two_stores(self):
        """Migrating an account and rotating its key on one store leaves the other store as it was"""
        _, other_store = self.add_store(self.other_release, self.cleanup)
        account = self.create_account()
        with self.shared_credentials():
            here, there = self.create_bucket(account), self.create_bucket(account, store=other_store)
        shared_there = self.s3(there, other_store)
        self.upload(shared_there, there)

        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        here.migrate_credential(self.apiclient)
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        self.assertEqual("account", self.read_bucket(there).credentialscope)
        self.assertFullAccess(shared_there, there)
        there.update(self.apiclient, policy="public")
        self.assertEqual(200, self.anonymous("GET", there, "file", other_store))
        there.update(self.apiclient, policy="private")

        Bucket.migrate_account(self.apiclient, account.id, other_store.id)
        there.migrate_credential(self.apiclient)
        there = self.read_bucket(there)
        Bucket.rotate_account_key(self.apiclient, account.id, other_store.id)
        self.assertKeyStopped(shared_there, there)
        self.assertEqual(b"content", self.download(self.s3(there, other_store), there))
        here = self.read_bucket(here)
        self.assertFullAccess(self.s3(here), here)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_24_one_gateway_added_as_two_stores(self):
        """Rotating the account key through one store keeps the other one working"""
        _, alias = self.add_store(self.release, self.cleanup)
        account = self.create_account()
        first, second = self.create_bucket(account), self.create_bucket(account, store=alias)
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        for bucket in (first, second):
            bucket.rotate_key(self.apiclient)
            self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

        account = self.create_account()
        with self.shared_credentials():
            first, second = self.create_bucket(account), self.create_bucket(account, store=alias)
        shared = self.s3(second)

        def stores_using_key():
            store = ObjectStoragePool.list(self.apiclient, id=self.store.id, accountid=account.id)[0]
            return getattr(store, "otherstoresusingaccountkey", None) or []

        Bucket.migrate_account(self.apiclient, account.id, self.store.id)
        first.migrate_credential(self.apiclient)
        self.assertEqual([alias.id], stores_using_key())
        self.assertRefused("still use it", Bucket.rotate_account_key, self.apiclient, account.id, self.store.id)
        self.assertFullAccess(shared, second)
        Bucket.migrate_account(self.apiclient, account.id, alias.id)
        second.migrate_credential(self.apiclient)
        self.assertEqual([], stores_using_key())
        Bucket.rotate_account_key(self.apiclient, account.id, self.store.id)
        self.assertKeyStopped(shared, second)
        for bucket in (first, second):
            bucket.rotate_key(self.apiclient)
            self.assertFullAccess(self.s3(self.read_bucket(bucket)), bucket)

    # Projects

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_25_project_migration(self):
        """A project whose buckets share one key is moved to a key per bucket, apart from its owner"""
        domain = Domain.create(self.apiclient, {"name": "pbc-" + uuid.uuid4().hex[:6]})
        self.cleanup.append(domain)
        owner, admin = [self.create_account(domainid=domain.id, admin=is_admin) for is_admin in (False, True)]
        as_owner = self.testClient.getUserApiClient(owner.user[0].username, domain.name, 0)
        as_admin = self.testClient.getUserApiClient(admin.user[0].username, domain.name, 2)
        project = Project.create(self.apiclient, self.services["project"], account=owner.name, domainid=domain.id)
        self.cleanup.append(project)
        with self.shared_credentials():
            bucket, own_bucket = self.create_bucket(projectid=project.id), self.create_bucket(owner)
        shared = self.s3(bucket)
        self.upload(shared, bucket)

        def state():
            store = ObjectStoragePool.list(self.apiclient, id=self.store.id, accountid=project.projectaccountid)[0]
            return store.accountcredentialscope, store.legacybuckets, store.accountkeyrotationpending

        self.assertEqual(("account", 1, False), state())
        self.assertRaises(Exception, Bucket.migrate_account, as_owner, project.projectaccountid, self.store.id)
        Bucket.migrate_account(as_admin, project.projectaccountid, self.store.id)
        self.assertEqual(("bucket", 1, True), state())
        bucket.migrate_credential(as_owner)
        bucket = self.read_bucket(bucket)
        self.assertEqual("bucket", bucket.credentialscope)
        self.assertEqual(("bucket", 0, True), state())
        Bucket.rotate_account_key(as_admin, project.projectaccountid, self.store.id)
        self.assertEqual(("bucket", 0, False), state())
        self.assertKeyStopped(shared, bucket)
        self.assertEqual(b"content", self.download(self.s3(bucket), bucket))
        self.assertFullAccess(self.s3(bucket), bucket)
        self.assertEqual("account", self.read_bucket(own_bucket).credentialscope)
        self.assertFullAccess(self.s3(own_bucket), own_bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_26_ceph_user_of_someone_else(self):
        """A Ceph user that CloudStack did not create is refused, whichever way the account is set up"""
        self.assertForeignUserIsLeftAlone()
        with self.shared_credentials():
            self.assertForeignUserIsLeftAlone()


class TestBucketCredentialsSquid(PerBucketCredentialScenarios, CephObjectStoreTestCase):
    release = "squid"
    other_release = "tentacle"


class TestBucketCredentialsTentacle(PerBucketCredentialScenarios, CephObjectStoreTestCase):
    release = "tentacle"
    other_release = "squid"


class TestBucketCredentialsReef(CephObjectStoreTestCase):
    """Ceph Reef has no RGW accounts, so its buckets share the account's key"""
    release = "reef"

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_01_buckets_share_the_account_key(self):
        """Buckets are created, switched to public and deleted as in earlier releases"""
        account = self.create_account()
        first, second = self.create_bucket(account), self.create_bucket(account, policy="public")
        self.assertEqual(["account", "account"], [first.credentialscope, second.credentialscope])
        self.assertEqual(first.accesskey, second.accesskey)
        for bucket in (first, second):
            self.upload(self.s3(first), bucket)
            self.assertFullAccess(self.s3(first), bucket)
        self.assertPrivate(first)
        self.assertPublic(second)
        first.update(self.apiclient, policy="public")
        second.update(self.apiclient, policy="private")
        self.assertPublic(first)
        self.assertPrivate(second)
        self.delete_bucket(first)
        self.assertNotIn(first.name, self.gateway_buckets())
        self.assertFullAccess(self.s3(second), second)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_02_migration_is_refused(self):
        """An account cannot be migrated, and keeps working"""
        account = self.create_account()
        bucket = self.create_bucket(account)
        self.assertRefused("does not support per-bucket credentials", Bucket.migrate_account, self.apiclient, account.id, self.store.id)
        self.assertRefused("does not support per-bucket credentials", bucket.migrate_credential, self.apiclient)
        self.assertRefused("still uses the account key", bucket.rotate_key, self.apiclient)
        self.assertEqual("account", self.read_bucket(bucket).credentialscope)
        self.assertFullAccess(self.s3(bucket), bucket)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_03_only_root_admins_see_what_the_store_lacks(self):
        """What keeps a store from per-bucket credentials is shown to root admins only"""
        store = ObjectStoragePool.list(self.apiclient, id=self.store.id)[0]
        self.assertFalse(store.perbucketcredentialsready)
        self.assertTrue(store.perbucketcredentialsissue)

        domain = Domain.create(self.apiclient, {"name": "pbc-" + uuid.uuid4().hex[:6]})
        self.cleanup.append(domain)
        for account_type in (0, 2):
            account = self.create_account(domainid=domain.id, admin=account_type == 2)
            caller = self.testClient.getUserApiClient(account.user[0].username, domain.name, account_type)
            store = ObjectStoragePool.list(caller, id=self.store.id)[0]
            for name in ("perbucketcredentialsready", "perbucketcredentialsissue"):
                self.assertIsNone(getattr(store, name, None), name)

    @attr(tags=["advanced", "smoke"], required_hardware="false")
    def test_04_ceph_user_of_someone_else(self):
        """A Ceph user that CloudStack did not create is refused"""
        self.assertForeignUserIsLeftAlone()
