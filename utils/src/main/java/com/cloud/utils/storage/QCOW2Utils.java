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

package com.cloud.utils.storage;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import com.cloud.utils.NumbersUtil;
import com.cloud.utils.UriUtils;
import com.cloud.utils.net.HttpClientCloudStackUserAgent;

public final class QCOW2Utils {
    protected static Logger LOGGER = LogManager.getLogger(QCOW2Utils.class);

    private static final int VIRTUALSIZE_HEADER_LOCATION = 24;
    private static final int VIRTUALSIZE_HEADER_LENGTH = 8;
    private static final int MAGIC_HEADER_LENGTH = 4;
    private static final byte[] QCOW2_MAGIC = {'Q', 'F', 'I', (byte) 0xfb};

    /**
     * Private constructor ->  This utility class cannot be instantiated.
     */
    private QCOW2Utils() {}

    /**
     * @return the header location of the virtual size field.
     */
    public static int getVirtualSizeHeaderLocation() {
        return VIRTUALSIZE_HEADER_LOCATION;
    }

    /**
     * @param path Path to a local file.
     * @return true if the file starts with the QCOW2 magic header, false otherwise or if it cannot be read.
     */
    public static boolean isQcow2(String path) {
        byte[] magic = new byte[MAGIC_HEADER_LENGTH];
        try (FileInputStream in = new FileInputStream(path)) {
            return in.read(magic) == MAGIC_HEADER_LENGTH && Arrays.equals(magic, QCOW2_MAGIC);
        } catch (IOException e) {
            LOGGER.debug("Unable to read the header of " + path + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * @param inputStream The QCOW2 object in stream format.
     * @return The virtual size of the QCOW2 object.
     */
    public static long getVirtualSize(InputStream inputStream, boolean isCompressed) throws IOException {
        if (isCompressed) {
            return getVirtualSizeFromInputStream(inputStream);
        }
        try (BufferedInputStream in = new BufferedInputStream(inputStream)) {
            byte[] header = in.readNBytes(VIRTUALSIZE_HEADER_LOCATION + VIRTUALSIZE_HEADER_LENGTH);
            if (header.length < VIRTUALSIZE_HEADER_LOCATION + VIRTUALSIZE_HEADER_LENGTH) {
                throw new IOException("Unable to read the qcow2 header");
            }
            if (!isQcow2Magic(header)) {
                throw new IOException("Invalid qcow2 magic header, the file is not a qcow2 image");
            }
            byte[] bytes = new byte[VIRTUALSIZE_HEADER_LENGTH];
            System.arraycopy(header, VIRTUALSIZE_HEADER_LOCATION, bytes, 0, VIRTUALSIZE_HEADER_LENGTH);
            return NumbersUtil.bytesToLong(bytes);
        }
    }

    private static boolean isQcow2Magic(byte[] header) {
        if (header == null || header.length < MAGIC_HEADER_LENGTH) {
            return false;
        }
        return header[0] == QCOW2_MAGIC[0]
                && header[1] == QCOW2_MAGIC[1]
                && header[2] == QCOW2_MAGIC[2]
                && header[3] == QCOW2_MAGIC[3];
    }

    private static long getVirtualSizeFromInputStream(InputStream inputStream) throws IOException {
        try {
            try {
                BufferedInputStream bufferedInputStream = new BufferedInputStream(inputStream);
                inputStream = new CompressorStreamFactory().createCompressorInputStream(bufferedInputStream);
            } catch (CompressorException e) {
                LOGGER.warn(e.getMessage());
            }

            byte[] inputBytes = inputStream.readNBytes(VIRTUALSIZE_HEADER_LOCATION + VIRTUALSIZE_HEADER_LENGTH);

            // Validate the header magic bytes
            if (!isQcow2Magic(inputBytes)) {
                return 0L;
            }

            ByteBuffer virtualSizeBytes = ByteBuffer.allocate(VIRTUALSIZE_HEADER_LENGTH);
            virtualSizeBytes.put(inputBytes, VIRTUALSIZE_HEADER_LOCATION, VIRTUALSIZE_HEADER_LENGTH);
            return virtualSizeBytes.getLong(0);
        } finally {
            if (inputStream != null) {
                try {
                    inputStream.close();
                } catch (final IOException e) {
                    LOGGER.warn("Failed to close input stream due to: " + e.getMessage());
                }
            }
        }
    }

    public static long getVirtualSizeFromUrl(String urlStr, boolean followRedirects) {
        HttpURLConnection httpConn = null;
        try {
            URI url = new URI(urlStr);
            httpConn = (HttpURLConnection)url.toURL().openConnection();
            httpConn.setRequestProperty(UriUtils.USER_AGENT, HttpClientCloudStackUserAgent.CLOUDSTACK_USER_AGENT);
            httpConn.setInstanceFollowRedirects(followRedirects);
            return getVirtualSize(httpConn.getInputStream(), UriUtils.isUrlForCompressedFile(urlStr));
        } catch (URISyntaxException e) {
            LOGGER.warn("Failed to validate for qcow2, malformed URL: " + urlStr + ", error: " + e.getMessage());
            throw new IllegalArgumentException("Invalid URL: " + urlStr);
        }  catch (IOException e) {
            LOGGER.warn("Failed to validate for qcow2, error: " + e.getMessage());
            throw new IllegalArgumentException("Failed to obtain the qcow2 virtual size of URL " + urlStr + ": " + e.getMessage());
        } finally {
            if (httpConn != null) {
                httpConn.disconnect();
            }
        }
    }
}
