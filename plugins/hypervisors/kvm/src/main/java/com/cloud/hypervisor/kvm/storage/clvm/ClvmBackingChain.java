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
package com.cloud.hypervisor.kvm.storage.clvm;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joda.time.Duration;

import com.cloud.utils.script.OutputInterpreter;
import com.cloud.utils.script.Script;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

public class ClvmBackingChain {
    private static final Logger LOGGER = LogManager.getLogger(ClvmBackingChain.class);
    private static final String TEMPLATE_LV_PREFIX = "template-";
    private static final int MAX_CHAIN_DEPTH = 64;

    private ClvmBackingChain() {
    }

    /** Backing LV paths of the given qcow2 LV, nearest first, excluding the image itself. */
    public static List<String> getBackingLvPaths(String lvPath) {
        List<String> backingPaths = new ArrayList<>();
        walkBackingLvPaths(lvPath, backingPaths::add);
        return backingPaths;
    }

    /** Visits each backing LV, nearest first; the visitor may activate it, as the next backing file is only readable afterwards. */
    public static void walkBackingLvPaths(String lvPath, Consumer<String> visitor) {
        String current = lvPath;
        for (int depth = 0; depth < MAX_CHAIN_DEPTH; depth++) {
            String backingPath = getDirectBackingLvPath(current);
            if (backingPath == null) {
                return;
            }
            visitor.accept(backingPath);
            current = backingPath;
        }
        LOGGER.warn("Backing chain of {} is deeper than {}; stopped walking it.", lvPath, MAX_CHAIN_DEPTH);
    }

    private static String getDirectBackingLvPath(String lvPath) {
        Script qemuImgInfo = new Script("qemu-img", Duration.millis(30000), LOGGER);
        qemuImgInfo.add("info", "--output=json", "-U", lvPath);
        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();
        String result = qemuImgInfo.execute(parser);
        if (result != null || parser.getLines() == null || parser.getLines().isEmpty()) {
            LOGGER.warn("Unable to read the backing file of {}: {}", lvPath, result);
            return null;
        }
        JsonElement backingFile = JsonParser.parseString(parser.getLines()).getAsJsonObject().get("backing-filename");
        if (backingFile == null || !backingFile.getAsString().startsWith("/dev/")) {
            return null;
        }
        return backingFile.getAsString();
    }

    /** Backing LVs that belong to the volume's own chain (VM snapshot layers), i.e. not shared templates. */
    public static List<String> getSnapshotLayerLvPaths(String lvPath) {
        List<String> layers = new ArrayList<>();
        for (String backingPath : getBackingLvPaths(lvPath)) {
            if (!backingPath.substring(backingPath.lastIndexOf(File.separator) + 1).startsWith(TEMPLATE_LV_PREFIX)) {
                layers.add(backingPath);
            }
        }
        return layers;
    }

    /** Bytes used by the file, or by the qcow2 data of a block device, whose own length is its LV size. */
    public static long getFileSize(String path) {
        if (!path.startsWith("/dev/")) {
            return new File(path).length();
        }
        Script qemuImgCheck = new Script("qemu-img", Duration.millis(60000), LOGGER);
        qemuImgCheck.add("check", "--output=json", "-U", path);
        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();
        qemuImgCheck.execute(parser);
        if (parser.getLines() == null || parser.getLines().isEmpty()) {
            LOGGER.warn("Unable to read the used size of {}.", path);
            return 0;
        }
        try {
            JsonElement imageEnd = JsonParser.parseString(parser.getLines()).getAsJsonObject().get("image-end-offset");
            return imageEnd == null ? 0 : imageEnd.getAsLong();
        } catch (JsonParseException | IllegalStateException e) {
            LOGGER.warn("Unable to read the used size of {}: {}", path, parser.getLines());
            return 0;
        }
    }
}
