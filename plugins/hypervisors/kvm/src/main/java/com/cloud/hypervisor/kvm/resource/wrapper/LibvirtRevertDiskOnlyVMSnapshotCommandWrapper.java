/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.cloud.hypervisor.kvm.resource.wrapper;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.commons.lang3.StringUtils;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.apache.cloudstack.utils.security.ParserUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import com.cloud.storage.Volume;
import com.cloud.utils.script.OutputInterpreter;
import com.cloud.utils.script.Script;

@ResourceWrapper(handles = RevertDiskOnlyVmSnapshotCommand.class)
public class LibvirtRevertDiskOnlyVMSnapshotCommandWrapper extends CommandWrapper<RevertDiskOnlyVmSnapshotCommand, Answer, LibvirtComputingResource> {

    @Override
    public Answer execute(RevertDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) {
        List<SnapshotObjectTO> snapshotObjectTos = cmd.getSnapshotObjectTos();

        String vmName = cmd.getVmName();
        logger.info("Reverting disk-only VM snapshot of VM [{}]", vmName);

        KVMStoragePoolManager storagePoolMgr = resource.getStoragePoolMgr();
        LibvirtUtilitiesHelper libvirtUtilitiesHelper = resource.getLibvirtUtilitiesHelper();

        HashMap<SnapshotObjectTO, String> snapshotToNewDeltaPath = new HashMap<>();
        try {
            SnapshotObjectTO rootVolumeSnapshot = getRootVolumeSnapshot(snapshotObjectTos);
            validateNvramRevertState(cmd, resource, rootVolumeSnapshot, storagePoolMgr);
            for (SnapshotObjectTO snapshotObjectTo : snapshotObjectTos) {
                KVMStoragePool kvmStoragePool = libvirtUtilitiesHelper.getPrimaryPoolFromDataTo(snapshotObjectTo, storagePoolMgr);

                String deltaPath = libvirtUtilitiesHelper.generateUUIDName();
                String snapshotFullPath = kvmStoragePool.getLocalPathFor(snapshotObjectTo.getPath());

                logger.debug("Creating new delta for volume [{}] as part of the disk-only VM snapshot revert process for VM [{}].", snapshotObjectTo.getVolume().getUuid(), vmName);
                storagePoolMgr.createVmSnapshotDelta(kvmStoragePool, deltaPath, snapshotFullPath);
                snapshotToNewDeltaPath.put(snapshotObjectTo, deltaPath);
            }
            restoreNvramIfNeeded(cmd, resource, rootVolumeSnapshot, storagePoolMgr);
            restoreMemoryStateIfNeeded(cmd, resource, snapshotToNewDeltaPath, rootVolumeSnapshot, storagePoolMgr);
        } catch (LibvirtException | QemuImgException | IOException | RuntimeException e) {
            logger.error("Exception while reverting disk-only VM snapshot for VM [{}]. Deleting leftover deltas.", vmName, e);
            for (SnapshotObjectTO snapshotObjectTo : snapshotObjectTos) {
                String newPath = snapshotToNewDeltaPath.get(snapshotObjectTo);

                if (newPath == null) {
                    continue;
                }

                KVMStoragePool kvmStoragePool = libvirtUtilitiesHelper.getPrimaryPoolFromDataTo(snapshotObjectTo, storagePoolMgr);
                try {
                    storagePoolMgr.deleteVmSnapshotDelta(kvmStoragePool, newPath);
                } catch (IOException | RuntimeException ex) {
                    logger.warn("Tried to delete leftover snapshot at [{}] failed.", newPath, ex);
                }
            }
            return new Answer(cmd, e);
        }

        List<VolumeObjectTO> volumeObjectTos = new ArrayList<>();
        for (SnapshotObjectTO snapshotObjectTo : snapshotObjectTos) {
            VolumeObjectTO volumeObjectTo = snapshotObjectTo.getVolume();

            KVMStoragePool kvmStoragePool = libvirtUtilitiesHelper.getPrimaryPoolFromDataTo(snapshotObjectTo, storagePoolMgr);

            storagePoolMgr.releaseVmSnapshotLayers(kvmStoragePool, kvmStoragePool.getLocalPathFor(volumeObjectTo.getPath()),
                    kvmStoragePool.getLocalPathFor(snapshotToNewDeltaPath.get(snapshotObjectTo)));
            try {
                storagePoolMgr.deleteVmSnapshotDelta(kvmStoragePool, volumeObjectTo.getPath());
            } catch (IOException ex) {
                logger.warn("Got an error while trying to delete old volume delta [{}], there might be trash on storage [{}].", volumeObjectTo.getPath(),
                        kvmStoragePool.getUuid());
            }
            volumeObjectTo.setPath(snapshotToNewDeltaPath.get(snapshotObjectTo));
            volumeObjectTos.add(volumeObjectTo);
        }

        return new RevertDiskOnlyVmSnapshotAnswer(cmd, volumeObjectTos);
    }

    /**
     * Brings a running VM back to the memory snapshot: the domain is stopped and restored from the memory image, with its disks pointed at the new deltas.
     */
    protected void restoreMemoryStateIfNeeded(RevertDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, Map<SnapshotObjectTO, String> snapshotToNewDeltaPath,
            SnapshotObjectTO rootVolumeSnapshot, KVMStoragePoolManager storagePoolMgr) throws IOException, LibvirtException {
        if (StringUtils.isBlank(cmd.getMemorySnapshotPath())) {
            return;
        }

        KVMStoragePool rootPool = resource.getLibvirtUtilitiesHelper().getPrimaryPoolFromDataTo(rootVolumeSnapshot, storagePoolMgr);
        String memoryDevicePath = storagePoolMgr.activateVmSnapshotMemoryFile(rootPool, cmd.getMemorySnapshotPath());
        try {
            Map<String, String> serialToNewDeltaPath = new HashMap<>();
            for (Map.Entry<SnapshotObjectTO, String> snapshotAndNewDelta : snapshotToNewDeltaPath.entrySet()) {
                KVMStoragePool pool = resource.getLibvirtUtilitiesHelper().getPrimaryPoolFromDataTo(snapshotAndNewDelta.getKey(), storagePoolMgr);
                serialToNewDeltaPath.put(resource.diskUuidToSerial(snapshotAndNewDelta.getKey().getVolume().getUuid()),
                        pool.getLocalPathFor(snapshotAndNewDelta.getValue()));
            }
            String savedXml = listenForVncOnThisHost(readSavedImageXml(memoryDevicePath), resource, cmd.getVmName());
            String domainXml = pointDisksAtNewDeltas(savedXml, serialToNewDeltaPath);
            Path domainXmlFile = Files.createTempFile("vm-snapshot-restore-", ".xml");
            try {
                Files.writeString(domainXmlFile, domainXml);
                destroyDomainIfRunning(resource, cmd.getVmName());
                restoreDomain(memoryDevicePath, domainXmlFile);
            } finally {
                Files.deleteIfExists(domainXmlFile);
            }
        } finally {
            try {
                storagePoolMgr.releaseVmSnapshotMemoryFile(rootPool, cmd.getMemorySnapshotPath());
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not deactivate the memory image [{}] after restoring VM [{}].", cmd.getMemorySnapshotPath(), cmd.getVmName(), e);
            }
        }
    }

    protected String readSavedImageXml(String memoryDevicePath) throws IOException {
        Script dumpXml = new Script("virsh", 60000, logger);
        dumpXml.add("save-image-dumpxml", memoryDevicePath);
        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();
        String result = dumpXml.execute(parser);
        if (result != null || StringUtils.isBlank(parser.getLines())) {
            throw new IOException(String.format("Unable to read the domain definition of the memory image [%s]: %s", memoryDevicePath, result));
        }
        return parser.getLines();
    }

    /** The VM may have migrated since the snapshot, and the saved VNC address only binds on the host it was taken on. */
    protected String listenForVncOnThisHost(String domainXml, LibvirtComputingResource resource, String vmName) {
        return new LibvirtMigrateCommandWrapper().replaceIpForVNCInDescFileAndNormalizePassword(domainXml, resource.getPrivateIp(), null, vmName);
    }

    /**
     * Disks are matched by serial, as deleting an older snapshot renames their layers. The saved chains are dropped for libvirt to read them from the
     * image headers.
     */
    protected String pointDisksAtNewDeltas(String domainXml, Map<String, String> serialToNewDeltaPath) throws IOException {
        try {
            Document document = ParserUtils.getSaferDocumentBuilderFactory().newDocumentBuilder().parse(new InputSource(new StringReader(domainXml)));
            Set<String> pendingSerials = new HashSet<>(serialToNewDeltaPath.keySet());
            NodeList disks = document.getElementsByTagName("disk");
            for (int i = 0; i < disks.getLength(); i++) {
                Element disk = (Element) disks.item(i);
                String serial = getChildText(disk, "serial");
                if (pendingSerials.remove(serial)) {
                    removeChildren(disk, "backingStore");
                    setSourcePath(disk, serialToNewDeltaPath.get(serial));
                }
            }
            if (!pendingSerials.isEmpty()) {
                throw new IOException(String.format("The memory image has no disk with serial %s; it does not belong to this snapshot.", pendingSerials));
            }
            StringWriter result = new StringWriter();
            ParserUtils.getSaferTransformerFactory().newTransformer().transform(new DOMSource(document), new StreamResult(result));
            return result.toString();
        } catch (ParserConfigurationException | SAXException | TransformerException e) {
            throw new IOException("Unable to update the disks in the domain definition of the memory image.", e);
        }
    }

    private String getChildText(Element parent, String tagName) {
        NodeList children = parent.getElementsByTagName(tagName);
        return children.getLength() == 0 ? null : children.item(0).getTextContent();
    }

    private void removeChildren(Element parent, String tagName) {
        NodeList children = parent.getElementsByTagName(tagName);
        while (children.getLength() > 0) {
            children.item(0).getParentNode().removeChild(children.item(0));
        }
    }

    private void setSourcePath(Element disk, String path) {
        Element source = (Element) disk.getElementsByTagName("source").item(0);
        source.setAttribute(source.hasAttribute("dev") ? "dev" : "file", path);
    }

    protected void destroyDomainIfRunning(LibvirtComputingResource resource, String vmName) throws LibvirtException {
        Domain domain = resource.getDomain(resource.getLibvirtUtilitiesHelper().getConnection(), vmName);
        if (domain == null) {
            return;
        }
        try {
            domain.destroy();
        } finally {
            domain.free();
        }
    }

    protected void restoreDomain(String memoryDevicePath, Path domainXmlFile) throws IOException {
        Script restore = new Script("virsh", 300000, logger);
        restore.add("restore", memoryDevicePath, "--xml", domainXmlFile.toString());
        String result = restore.execute();
        if (result != null) {
            throw new IOException(String.format("Unable to restore the VM from the memory image [%s]: %s", memoryDevicePath, result));
        }
    }

    protected SnapshotObjectTO getRootVolumeSnapshot(List<SnapshotObjectTO> snapshotObjectTos) {
        return snapshotObjectTos.stream()
                .filter(snapshotObjectTO -> Volume.Type.ROOT.equals(snapshotObjectTO.getVolume().getVolumeType()))
                .findFirst()
                .orElse(null);
    }

    protected void validateNvramRevertState(RevertDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, SnapshotObjectTO rootVolumeSnapshot,
            KVMStoragePoolManager storagePoolMgr) throws IOException, LibvirtException {
        String activeNvramPath = resource.getUefiNvramPath(cmd.getVmUuid());
        if (StringUtils.isBlank(cmd.getNvramSnapshotPath())) {
            if (cmd.isUefiEnabled()) {
                throw new IOException(String.format("Cannot safely revert disk-only VM snapshot for UEFI VM [%s] because the snapshot does not contain NVRAM state.",
                        cmd.getVmName()));
            }
            return;
        }

        if (StringUtils.isBlank(activeNvramPath)) {
            throw new IOException(String.format("Unable to determine the active UEFI NVRAM path for VM [%s].", cmd.getVmName()));
        }

        Path snapshotNvramPath = getNvramSnapshotAbsolutePath(cmd.getNvramSnapshotPath(), rootVolumeSnapshot, resource, storagePoolMgr);
        if (!Files.exists(snapshotNvramPath)) {
            throw new IOException(String.format("Unable to find the UEFI NVRAM snapshot [%s] for VM [%s].", cmd.getNvramSnapshotPath(), cmd.getVmName()));
        }
    }

    protected void restoreNvramIfNeeded(RevertDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, SnapshotObjectTO rootVolumeSnapshot,
            KVMStoragePoolManager storagePoolMgr) throws IOException, LibvirtException {
        if (StringUtils.isBlank(cmd.getNvramSnapshotPath())) {
            return;
        }

        String activeNvramPath = resource.getUefiNvramPath(cmd.getVmUuid());
        if (StringUtils.isBlank(activeNvramPath)) {
            throw new IOException(String.format("Unable to determine the active UEFI NVRAM path for VM [%s].", cmd.getVmName()));
        }

        Path snapshotNvramPath = getNvramSnapshotAbsolutePath(cmd.getNvramSnapshotPath(), rootVolumeSnapshot, resource, storagePoolMgr);
        if (!Files.exists(snapshotNvramPath)) {
            throw new IOException(String.format("Unable to find the UEFI NVRAM snapshot [%s] for VM [%s].", cmd.getNvramSnapshotPath(), cmd.getVmName()));
        }

        try {
            replaceNvramAtomically(snapshotNvramPath, Path.of(activeNvramPath));
        } finally {
            storagePoolMgr.releaseVmSnapshotSidecarPath(resource.getLibvirtUtilitiesHelper().getPrimaryPoolFromDataTo(rootVolumeSnapshot, storagePoolMgr), snapshotNvramPath);
        }
    }

    protected void replaceNvramAtomically(Path snapshotNvramPath, Path activeNvramPath) throws IOException {
        Path targetDirectory = activeNvramPath.getParent();
        if (targetDirectory != null) {
            Files.createDirectories(targetDirectory);
        }

        Path temporaryNvramPath = Files.createTempFile(targetDirectory, activeNvramPath.getFileName().toString(), ".tmp");
        try {
            copyNvramSnapshotToTemporaryPath(snapshotNvramPath, temporaryNvramPath);
            moveTemporaryNvramIntoPlace(temporaryNvramPath, activeNvramPath);
        } finally {
            Files.deleteIfExists(temporaryNvramPath);
        }
    }

    protected void copyNvramSnapshotToTemporaryPath(Path snapshotNvramPath, Path temporaryNvramPath) throws IOException {
        Files.copy(snapshotNvramPath, temporaryNvramPath, StandardCopyOption.REPLACE_EXISTING);
    }

    protected void moveTemporaryNvramIntoPlace(Path temporaryNvramPath, Path activeNvramPath) throws IOException {
        try {
            Files.move(temporaryNvramPath, activeNvramPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporaryNvramPath, activeNvramPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    protected Path getNvramSnapshotAbsolutePath(String nvramSnapshotPath, SnapshotObjectTO rootVolumeSnapshot, LibvirtComputingResource resource,
            KVMStoragePoolManager storagePoolMgr) throws IOException, LibvirtException {
        if (rootVolumeSnapshot == null) {
            throw new IOException("Unable to locate the root volume snapshot while handling the UEFI NVRAM state.");
        }

        KVMStoragePool storagePool = resource.getLibvirtUtilitiesHelper().getPrimaryPoolFromDataTo(rootVolumeSnapshot, storagePoolMgr);
        return storagePoolMgr.getVmSnapshotSidecarPath(storagePool, nvramSnapshotPath);
    }
}
