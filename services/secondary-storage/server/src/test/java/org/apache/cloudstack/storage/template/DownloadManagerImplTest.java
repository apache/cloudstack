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
package org.apache.cloudstack.storage.template;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.storage.command.DownloadCommand.ResourceType;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.storage.Storage.ImageFormat;
import com.cloud.storage.template.S3TemplateDownloader;
import com.cloud.storage.template.TemplateDownloader;
import com.cloud.storage.template.TemplateDownloader.Status;

@RunWith(MockitoJUnitRunner.class)
public class DownloadManagerImplTest {

    @InjectMocks
    DownloadManagerImpl downloadManager = new DownloadManagerImpl();

    @Test
    public void testGetSnapshotInstallNameFromDownloadUrl() {
        Map<String, String> urlNames = Map.of(
                "http://HOST/copy/SecStorage/e7d75b93-08f3-3488-8089-632c5c3854bf/snapshots/2/8/8d4cd8d8-c66f-4cbe-88ce-0bf99e26fe79.vhd", "8d4cd8d8-c66f-4cbe-88ce-0bf99e26fe79.vhd",
                "http://HOST/copy/SecStorage/24492d16-66a6-34df-84ea-cc335e7d5b4a/snapshots/2/6/a84ee92d-43cf-4151-908d-1e8ea6c43d35", "a84ee92d-43cf-4151-908d-1e8ea6c43d35",
                "http://HOST/copy/SecStorage/0e3ec9a5-e23d-3edc-bc0f-ce6e641e12c3/snapshots/2/28/ce0e1e42-9268-414c-a874-1802d2d7b429/ce0e1e42-9268-414c-a874-1802d2d7b429.vmdk", "ce0e1e42-9268-414c-a874-1802d2d7b429/ce0e1e42-9268-414c-a874-1802d2d7b429.vmdk"
        );
        for (Map.Entry<String, String> entry: urlNames.entrySet()) {
            String url = entry.getKey();
            String filename = entry.getValue();
            String name = downloadManager.getSnapshotInstallNameFromDownloadUrl(url);
            Assert.assertEquals(filename, name);
        }
    }

    private static byte[] qcow2Header(long backingFileOffset) {
        ByteBuffer header = ByteBuffer.allocate(80);
        header.put(new byte[] {'Q', 'F', 'I', (byte) 0xfb});
        header.putInt(3);
        header.putLong(backingFileOffset);
        header.putInt(0);
        header.putInt(16);
        header.putLong(1024L * 1024L);
        return header.array();
    }

    @SuppressWarnings("unchecked")
    private void addJob(String jobId, TemplateDownloader td) throws Exception {
        Class<?> jobClass = Class.forName(DownloadManagerImpl.class.getName() + "$DownloadJob");
        Constructor<?> constructor = jobClass.getDeclaredConstructor(TemplateDownloader.class, String.class, long.class, String.class, ImageFormat.class,
                boolean.class, Long.class, String.class, String.class, String.class, ResourceType.class);
        constructor.setAccessible(true);
        Object job = constructor.newInstance(td, jobId, 1L, "template", ImageFormat.QCOW2, true, 1L, "template", null, "template/tmpl/1/1", ResourceType.TEMPLATE);
        Field jobsField = DownloadManagerImpl.class.getDeclaredField("jobs");
        jobsField.setAccessible(true);
        ((Map<String, Object>) jobsField.get(downloadManager)).put(jobId, job);
    }

    /**
     * Mocks an S3 downloader that, like the real one, only hands out the uploaded object while its status is DOWNLOAD_FINISHED.
     */
    private S3TemplateDownloader mockS3Downloader(byte[] content, AtomicReference<Status> status) {
        S3TemplateDownloader td = Mockito.mock(S3TemplateDownloader.class);
        Mockito.when(td.getFileExtension()).thenReturn("qcow2");
        Mockito.when(td.getDownloadUrl()).thenReturn("http://localhost/template.qcow2");
        Mockito.doAnswer(invocation -> {
            status.set(invocation.getArgument(0));
            return null;
        }).when(td).setStatus(Mockito.any(Status.class));
        Mockito.when(td.getS3ObjectInputStream()).thenAnswer(invocation ->
                status.get() == Status.DOWNLOAD_FINISHED && content != null ? new ByteArrayInputStream(content) : null);
        return td;
    }

    @Test
    public void testSetDownloadStatusS3Qcow2WithBackingFileIsRejected() throws Exception {
        AtomicReference<Status> status = new AtomicReference<>(Status.DOWNLOAD_FINISHED);
        S3TemplateDownloader td = mockS3Downloader(qcow2Header(512L), status);
        addJob("job", td);

        downloadManager.setDownloadStatus("job", Status.DOWNLOAD_FINISHED);

        Assert.assertEquals(Status.UNRECOVERABLE_ERROR, status.get());
        Mockito.verify(td, Mockito.never()).setStatus(Status.POST_DOWNLOAD_FINISHED);
        Mockito.verify(td).cleanupAfterError();
    }

    @Test
    public void testSetDownloadStatusS3Qcow2UnreadableIsRejected() throws Exception {
        AtomicReference<Status> status = new AtomicReference<>(Status.DOWNLOAD_FINISHED);
        S3TemplateDownloader td = mockS3Downloader(null, status);
        addJob("job", td);

        downloadManager.setDownloadStatus("job", Status.DOWNLOAD_FINISHED);

        Assert.assertEquals(Status.UNRECOVERABLE_ERROR, status.get());
        Mockito.verify(td, Mockito.never()).setStatus(Status.POST_DOWNLOAD_FINISHED);
        Mockito.verify(td).cleanupAfterError();
    }

    @Test
    public void testSetDownloadStatusS3ValidQcow2IsAccepted() throws Exception {
        AtomicReference<Status> status = new AtomicReference<>(Status.DOWNLOAD_FINISHED);
        S3TemplateDownloader td = mockS3Downloader(qcow2Header(0L), status);
        addJob("job", td);

        downloadManager.setDownloadStatus("job", Status.DOWNLOAD_FINISHED);

        Assert.assertEquals(Status.POST_DOWNLOAD_FINISHED, status.get());
        Mockito.verify(td, Mockito.never()).cleanupAfterError();
        Assert.assertEquals(1024L * 1024L, downloadManager.getDownloadTemplateSize("job"));
    }
}
