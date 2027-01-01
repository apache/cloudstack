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
package org.apache.cloudstack.direct.download;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.InjectMocks;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.Map;

public class MetalinkDirectTemplateDownloaderTest extends BaseDirectTemplateDownloaderTest {

    @InjectMocks
    protected MetalinkDirectTemplateDownloader metalinkDownloader = new MetalinkDirectTemplateDownloader(httpsUrl, 1000, 1000, false);
    @Test
    public void testCheckUrlMetalink() {
        metalinkDownloader.downloader = httpsDownloader;
        boolean result = metalinkDownloader.checkUrl(httpsUrl);
        Assert.assertTrue(result);
    }

    @Test
    public void testGetRemoteFileSizeUsesDownloaderForInnerUrlScheme() {
        String nfsInnerUrl = "nfs://93.184.216.35/export/t.qcow2";
        String httpsInnerUrl = "https://93.184.216.34/t.qcow2";

        DirectTemplateDownloader nfsDownloader = Mockito.mock(DirectTemplateDownloader.class);
        Mockito.when(nfsDownloader.checkUrl(nfsInnerUrl)).thenReturn(true);
        Mockito.when(nfsDownloader.getRemoteFileSize(nfsInnerUrl, "qcow2")).thenReturn(2048L);

        DirectTemplateDownloader httpsDownloaderForInner = Mockito.mock(DirectTemplateDownloader.class);

        MetalinkDirectTemplateDownloader downloader = new MetalinkDirectTemplateDownloader(httpsUrl, 1000, 1000, false) {
            @Override
            protected DirectTemplateDownloader createDownloaderForMetalinks(String url, Long templateId,
                        String destPoolPath, String checksum, Map<String, String> headers, Integer connectTimeout,
                        Integer soTimeout, Integer connectionRequestTimeout, String temporaryDownloadPath) {
                if (url.startsWith("nfs:")) {
                    return nfsDownloader;
                }
                return httpsDownloaderForInner;
            }
        };
        DirectTemplateDownloader outerDownloader = Mockito.mock(DirectTemplateDownloader.class);
        Mockito.when(outerDownloader.getMetalinkUrls(httpsUrl))
                .thenReturn(Arrays.asList(nfsInnerUrl, httpsInnerUrl));
        downloader.downloader = outerDownloader;

        Assert.assertEquals(Long.valueOf(2048L), downloader.getRemoteFileSize(httpsUrl, "qcow2"));
        Mockito.verify(nfsDownloader).getRemoteFileSize(nfsInnerUrl, "qcow2");
        Mockito.verify(httpsDownloaderForInner, Mockito.never()).getRemoteFileSize(Mockito.anyString(), Mockito.anyString());
    }
}
