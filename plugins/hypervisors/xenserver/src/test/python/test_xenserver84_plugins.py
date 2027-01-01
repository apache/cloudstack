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

"""Unit tests for the xenserver84 XAPI storage plugins.

The plugins ``cloud-plugin-storage`` and ``vmopsSnapshot`` run on XenServer 8.4
and XCP-ng 8.3 hosts and import the host's storage manager (sm) modules. These
tests load them against stubbed sm modules, in both the layout from before the
XCP-ng sm refactor (``vhdutil``/``lvhdutil`` modules) and the one after it
(``VhdUtil`` class, ``constants``, ``lvmcowutil``).

Run from the repository root with::

    python3 -m unittest discover -s plugins/hypervisors/xenserver/src/test/python -v
"""

import importlib.machinery
import importlib.util
import os
import pathlib
import sys
import tempfile
import types
import unittest
from unittest import mock

REPO_ROOT = pathlib.Path(__file__).resolve().parents[6]
PLUGIN_DIR = REPO_ROOT / "scripts" / "vm" / "hypervisor" / "xenserver" / "xenserver84"

SR_MOUNT_BASE = "/var/run/sr-mount"
VG_PREFIX = "VG_XenStorage-"
VG_LOCATION = "/dev"


class XenError(Exception):
    pass


def lvm_extract_uuid(path):
    return "lvm-uuid-of-" + path


def file_extract_uuid(path):
    return "file-uuid-of-" + path


def _module(name, **attrs):
    module = types.ModuleType(name)
    for key, value in attrs.items():
        setattr(module, key, value)
    return module


def _common_stubs(default_tap):
    """Modules every plugin imports, whatever the sm layout."""
    return {
        "XenAPIPlugin": _module("XenAPIPlugin", dispatch=mock.MagicMock()),
        "SR": _module("SR", MOUNT_BASE=SR_MOUNT_BASE, DEFAULT_TAP=default_tap),
        "VDI": _module("VDI"),
        "SRCommand": _module("SRCommand"),
        "lvutil": _module("lvutil"),
        "util": _module("util", CommandException=type("CommandException", (Exception,), {}),
                        pread2=mock.MagicMock()),
        "xs_errors": _module("xs_errors", XenError=XenError),
        "cleanup": _module("cleanup", FileVDI=type("FileVDI", (), {"extractUuid": staticmethod(file_extract_uuid)})),
        "cloudstack_pluginlib": _module("cloudstack_pluginlib", setup_logging=mock.MagicMock()),
    }


def refactored_sm_stubs():
    """XCP-ng sm >= 3.2.12-17.2: vhdutil is a class, lvhdutil is gone and DEFAULT_TAP lists qcow2."""
    vhd_util = mock.MagicMock(name="VhdUtil-instance")
    stubs = _common_stubs("vhd,qcow2")
    stubs.update({
        "constants": _module("constants", VG_PREFIX=VG_PREFIX, VG_LOCATION=VG_LOCATION),
        "lvmcowutil": _module("lvmcowutil",
                              LvmCowUtil=type("LvmCowUtil", (), {"extractUuid": staticmethod(lvm_extract_uuid)})),
        "vhdutil": _module("vhdutil", VhdUtil=mock.MagicMock(return_value=vhd_util)),
        "lvhdutil": None,
    })
    return stubs, vhd_util


def legacy_sm_stubs():
    """XenServer sm and XCP-ng sm before the refactor: module level vhdutil and lvhdutil."""
    vhd_util = _module("vhdutil", getParent=mock.MagicMock(), getVHDInfoLVM=mock.MagicMock(),
                       getSizePhys=mock.MagicMock(), setHidden=mock.MagicMock())
    stubs = _common_stubs("vhd")
    stubs.update({
        "constants": None,
        "lvmcowutil": None,
        "vhdutil": vhd_util,
        "lvhdutil": _module("lvhdutil", VG_PREFIX=VG_PREFIX, VG_LOCATION=VG_LOCATION,
                            extractUuid=lvm_extract_uuid),
    })
    return stubs, vhd_util


def load_plugin(name, stubs):
    """Import an extensionless plugin file with the given modules in sys.modules (None blocks an import)."""
    loader = importlib.machinery.SourceFileLoader("plugin_" + name.replace("-", "_"), str(PLUGIN_DIR / name))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    dont_write_bytecode = sys.dont_write_bytecode
    sys.dont_write_bytecode = True
    try:
        with mock.patch.dict(sys.modules, stubs):
            loader.exec_module(module)
    finally:
        sys.dont_write_bytecode = dont_write_bytecode
    return module


class PluginTestMixin(object):
    """Tests shared by both plugins and both sm layouts; subclasses set PLUGIN and STUBS."""

    PLUGIN = None
    STUBS = None

    def setUp(self):
        stubs, self.vhd_util = type(self).STUBS()
        self.plugin = load_plugin(self.PLUGIN, stubs)
        self.lvm_info = self.vhd_util.getVHDInfoLVM if isinstance(self.vhd_util, types.ModuleType) \
            else self.vhd_util.getInfoFromLVM

    def test_shim_exposes_volume_group_constants(self):
        self.assertEqual(VG_PREFIX, self.plugin.VG_PREFIX)
        self.assertEqual(VG_LOCATION, self.plugin.VG_LOCATION)

    def test_shim_uses_lvm_uuid_extractor(self):
        self.assertIs(lvm_extract_uuid, self.plugin.lvhdutil_extractUuid)

    def test_vhd_name_on_file_sr_ignores_default_tap(self):
        self.assertEqual("abc.vhd", self.plugin.getVHD("abc", False))

    def test_vhd_name_on_lvm_sr_is_the_lv_name(self):
        self.assertEqual("VHD-abc", self.plugin.getVHD("abc", True))

    def test_backup_vhd_name_ignores_default_tap(self):
        self.assertEqual("abc.vhd", self.plugin.getBackupVHD("abc"))

    def test_primary_sr_path_on_file_sr(self):
        self.assertEqual(SR_MOUNT_BASE + "/sr1", self.plugin.getPrimarySRPath("sr1", False))

    def test_primary_sr_path_on_lvm_sr(self):
        self.assertEqual("/dev/VG_XenStorage-sr1", self.plugin.getPrimarySRPath("sr1", True))

    def test_is_volume_available_for_symlink(self):
        with tempfile.TemporaryDirectory() as tmp:
            link = os.path.join(tmp, "VHD-abc")
            os.symlink(os.path.join(tmp, "target"), link)
            self.assertTrue(self.plugin.isVolumeAvailable(link))

    def test_is_volume_not_available_for_regular_file(self):
        with tempfile.NamedTemporaryFile() as regular:
            self.assertFalse(self.plugin.isVolumeAvailable(regular.name))

    def test_is_volume_not_available_for_missing_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertFalse(self.plugin.isVolumeAvailable(os.path.join(tmp, "missing")))

    def test_get_parent_on_file_sr_uses_file_uuid_extractor(self):
        self.vhd_util.getParent.return_value = "parent"
        self.assertEqual("parent", self.plugin.getParent("/p/abc.vhd", False))
        self.vhd_util.getParent.assert_called_once_with("/p/abc.vhd", file_extract_uuid)

    def test_get_parent_on_lvm_sr_uses_lvm_uuid_extractor(self):
        self.vhd_util.getParent.return_value = "parent"
        self.assertEqual("parent", self.plugin.getParent("/dev/vg/VHD-abc", True))
        self.vhd_util.getParent.assert_called_once_with("/dev/vg/VHD-abc", lvm_extract_uuid)

    def test_get_parent_failure_raises_xen_error(self):
        self.vhd_util.getParent.side_effect = RuntimeError("vhd-util failed")
        with self.assertRaises(XenError):
            self.plugin.getParent("/p/abc.vhd", False)

    def test_scan_parent_reads_lvm_vhd_info(self):
        self.lvm_info.return_value = types.SimpleNamespace(parentUuid="parent")
        self.assertEqual("parent", self.plugin.scanParent("/dev/VG_XenStorage-sr1/VHD-abc"))
        self.lvm_info.assert_called_once_with("VHD-abc", lvm_extract_uuid, "VG_XenStorage-sr1")

    def test_scan_parent_failure_raises_xen_error(self):
        self.lvm_info.side_effect = RuntimeError("vhd-util failed")
        with self.assertRaises(XenError):
            self.plugin.scanParent("/dev/VG_XenStorage-sr1/VHD-abc")

    def test_get_vhd_parent_on_file_sr_queries_vhd_file(self):
        self.vhd_util.getParent.return_value = "base"
        args = {"primaryStorageSRUuid": "sr1", "snapshotUuid": "snap", "isISCSI": "false"}
        self.assertEqual("base", self.plugin.getVhdParent(None, args))
        self.vhd_util.getParent.assert_called_once_with(SR_MOUNT_BASE + "/sr1/snap.vhd", file_extract_uuid)

    def test_get_vhd_parent_on_lvm_sr_scans_logical_volume(self):
        self.lvm_info.return_value = types.SimpleNamespace(parentUuid="base")
        args = {"primaryStorageSRUuid": "sr1", "snapshotUuid": "snap", "isISCSI": "true"}
        with mock.patch.object(self.plugin, "isVolumeAvailable", return_value=True) as available:
            self.assertEqual("base", self.plugin.getVhdParent(None, args))
        available.assert_called_with("/dev/VG_XenStorage-sr1/VHD-snap")


class VmopsSnapshotTestMixin(PluginTestMixin):
    """Tests for the snapshot functions only vmopsSnapshot has."""

    PLUGIN = "vmopsSnapshot"

    def test_get_snapshot_size_reads_vhd_file(self):
        self.vhd_util.getSizePhys.return_value = 4096
        args = {"primaryStorageSRUuid": "sr1", "snapshotUuid": "snap", "isISCSI": "false"}
        self.assertEqual("4096", self.plugin.getSnapshotSize(None, args))
        self.vhd_util.getSizePhys.assert_called_once_with(SR_MOUNT_BASE + "/sr1/snap.vhd")

    def test_backup_snapshot_writes_vhd_backup_and_chains_it(self):
        self.vhd_util.getParent.return_value = "base"
        self.vhd_util.getSizePhys.return_value = 4096
        args = {"primaryStorageSRUuid": "sr1", "secondaryStorageMountPath": "nfs:/export",
                "snapshotUuid": "snap", "prevBackupUuid": "snapshots/2/3/prev", "backupUuid": "new",
                "isISCSI": "false", "path": "snapshots/2/3", "localMountPoint": "/var/run/cloud_mount/x"}
        with mock.patch.object(self.plugin, "mountSnapshotsDir", return_value="/backups"), \
                mock.patch.object(self.plugin, "isfile") as isfile, \
                mock.patch.object(self.plugin, "copyfile") as copyfile, \
                mock.patch.object(self.plugin, "setParent") as set_parent:
            self.assertEqual("1#new#4096", self.plugin.backupSnapshot(None, args))
        isfile.assert_any_call(SR_MOUNT_BASE + "/sr1/base.vhd", False)
        isfile.assert_any_call("/backups/prev.vhd", False)
        copyfile.assert_called_once_with(SR_MOUNT_BASE + "/sr1/base.vhd", "/backups/new.vhd", False)
        self.vhd_util.setHidden.assert_called_once_with("/backups/new.vhd", False)
        set_parent.assert_called_once_with("/backups/prev.vhd", "/backups/new.vhd")

    def test_delete_snapshot_backup_removes_vhd_file(self):
        cwd = os.getcwd()
        self.addCleanup(os.chdir, cwd)
        with tempfile.TemporaryDirectory() as tmp:
            backup = os.path.join(tmp, "old.vhd")
            open(backup, "w").close()
            args = {"secondaryStorageMountPath": "nfs:/export", "backupUUID": "old",
                    "path": "snapshots/2/3", "localMountPoint": "/var/run/cloud_mount/x"}
            with mock.patch.object(self.plugin, "mountSnapshotsDir", return_value=tmp):
                self.assertEqual("1", self.plugin.deleteSnapshotBackup(None, args))
            os.chdir(cwd)
            self.assertFalse(os.path.exists(backup))


class CloudPluginStorageRefactoredSmTest(PluginTestMixin, unittest.TestCase):
    PLUGIN = "cloud-plugin-storage"
    STUBS = staticmethod(refactored_sm_stubs)


class CloudPluginStorageLegacySmTest(PluginTestMixin, unittest.TestCase):
    PLUGIN = "cloud-plugin-storage"
    STUBS = staticmethod(legacy_sm_stubs)


class VmopsSnapshotRefactoredSmTest(VmopsSnapshotTestMixin, unittest.TestCase):
    STUBS = staticmethod(refactored_sm_stubs)


class VmopsSnapshotLegacySmTest(VmopsSnapshotTestMixin, unittest.TestCase):
    STUBS = staticmethod(legacy_sm_stubs)


class ShimSelectionTest(unittest.TestCase):
    """The shim must pick the sm API by feature and bind the matching callables."""

    def test_refactored_sm_binds_vhd_util_instance(self):
        stubs, vhd_util = refactored_sm_stubs()
        plugin = load_plugin("vmopsSnapshot", stubs)
        self.assertIs(vhd_util.getParent, plugin.vhdutil_getParent)
        self.assertIs(vhd_util.getInfoFromLVM, plugin.vhdutil_getVHDInfoLVM)
        self.assertIs(vhd_util.getSizePhys, plugin.vhdutil_getSizePhys)
        self.assertIs(vhd_util.setHidden, plugin.vhdutil_setHidden)

    def test_legacy_sm_binds_module_functions(self):
        stubs, vhd_util = legacy_sm_stubs()
        plugin = load_plugin("vmopsSnapshot", stubs)
        self.assertIs(vhd_util.getParent, plugin.vhdutil_getParent)
        self.assertIs(vhd_util.getVHDInfoLVM, plugin.vhdutil_getVHDInfoLVM)
        self.assertIs(vhd_util.getSizePhys, plugin.vhdutil_getSizePhys)
        self.assertIs(vhd_util.setHidden, plugin.vhdutil_setHidden)

    def test_plugins_load_without_any_lvhdutil(self):
        for name in ("cloud-plugin-storage", "vmopsSnapshot"):
            with self.subTest(plugin=name):
                stubs, _ = refactored_sm_stubs()
                self.assertIsNotNone(load_plugin(name, stubs))

    def test_plugins_register_their_xapi_entry_points_only_when_run_as_script(self):
        for name in ("cloud-plugin-storage", "vmopsSnapshot"):
            with self.subTest(plugin=name):
                stubs, _ = refactored_sm_stubs()
                load_plugin(name, stubs)
                stubs["XenAPIPlugin"].dispatch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
