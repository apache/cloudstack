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

package com.cloud.template;

import java.util.concurrent.atomic.AtomicReference;

import com.cloud.storage.TemplateProfile;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import org.apache.cloudstack.api.command.user.iso.GetUploadParamsForIsoCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.storage.datastore.db.ImageStoreDao;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

public class IsoPostUploadChecksumTest {
    @Test
    public void preparePreservesIsoChecksum() throws Exception {
        verifyPreparedChecksum("{SHA-256}" + "a".repeat(64));
    }

    @Test
    public void prepareAllowsIsoWithoutChecksum() throws Exception {
        verifyPreparedChecksum(null);
    }

    private void verifyPreparedChecksum(String expectedChecksum) throws Exception {
        AtomicReference<String> preparedChecksum = new AtomicReference<>();
        TemplateProfile profile = Mockito.mock(TemplateProfile.class);
        HypervisorTemplateAdapter adapter = Mockito.mock(HypervisorTemplateAdapter.class, invocation -> {
            if (invocation.getMethod().getName().equals("prepare") && invocation.getArguments().length == 29) {
                preparedChecksum.set(invocation.getArgument(16));
                return profile;
            }
            return Mockito.CALLS_REAL_METHODS.answer(invocation);
        });
        adapter._accountMgr = Mockito.mock(AccountManager.class);
        adapter._imgStoreDao = Mockito.mock(ImageStoreDao.class);
        ((TemplateAdapterBase) adapter).templateMgr = Mockito.mock(TemplateManager.class);
        GetUploadParamsForIsoCmd cmd = Mockito.mock(GetUploadParamsForIsoCmd.class);
        Mockito.when(cmd.getChecksum()).thenReturn(expectedChecksum);
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        try {
            Assert.assertSame(profile, adapter.prepare(cmd));
            Assert.assertEquals(expectedChecksum, preparedChecksum.get());
        } finally {
            CallContext.unregister();
        }
    }
}
