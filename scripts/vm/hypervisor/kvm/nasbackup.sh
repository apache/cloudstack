#!/usr/bin/bash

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

set -eo pipefail

# CloudStack B&R NAS Backup and Recovery Tool for KVM

# TODO: do libvirt/logging etc checks

### Declare variables ###

OP=""
VM=""
NAS_TYPE=""
NAS_ADDRESS=""
MOUNT_OPTS=""
BACKUP_DIR=""
DISK_PATHS=""
QUIESCE=""
QUIESCE_TIMEOUT=""    # Seconds to wait for the guest agent freeze/thaw; empty => libvirt default
# StorPool volumes cloned via sp_create_backup_source_disk during this run, so cleanup() can
# always release them even if the script exits before their normal per-disk cleanup runs.
SP_CLEANUP_VOLUMES=()
# Incremental backup parameters (all optional; legacy callers omit them)
MODE=""               # "full" or "incremental"; empty => legacy full-only behavior (no checkpoint created)
METHOD="qcow2"        # How the backup is taken: "qcow2" (push mode, incrementals from dirty bitmaps) or
                      # "content" (pull mode, incrementals by content comparison; raw block storage) or
                      # "rbd" (Ceph-native, incrementals from rbd export-diff --from-snap)
BITMAP_NEW=""         # Anchor to create with this backup: a QEMU bitmap/checkpoint name for qcow2
                      # chains (e.g. "backup-1711586400"), an RBD snapshot name for the rbd method
BITMAP_PARENT=""      # Anchor to read changes since (incremental modes only)
PARENT_PATHS=""       # For incremental: comma-separated list of parent backup file paths,
                      # one per VM volume in the same order as DISK_PATHS. Each new qcow2
                      # is rebased onto its corresponding parent file. Required because
                      # data-disk backup files don't share the root volume's UUID, so
                      # each disk must be rebased onto its own parent.
SCRATCH_DEVS=""       # Pull mode: comma-separated list of copy-before-write scratch block devices, one
                      # per VM volume in the same order as DISK_PATHS, created by the agent on the
                      # VM's primary storage and at least as large as the disk plus qcow2 metadata.
PULL_WORK_PARENT="/var/tmp"   # Parent dir for the pull-mode work dir (NBD socket + backup XML)
logFile="/var/log/cloudstack/agent/agent.log"
UNMOUNT_TIMEOUT=60
EXIT_CLEANUP_FAILED=20
BACKUP_JOB_ACTIVE=0
PULL_WORK_DIR=""      # Work dir of a running pull-mode backup, removed by on_pull_backup_exit()
# Another backup of the same VM is running on this host. The agent must not touch the guest then, as that
# backup may be the one holding it frozen or paused.
EXIT_BACKUP_IN_PROGRESS=21

log() {
  [[ "$verb" -eq 1 ]] && builtin echo "$@"
  if [[ "$1" == "-ne"  || "$1" == "-e" || "$1" == "-n" ]]; then
    builtin echo -e "$(date '+%Y-%m-%d %H-%M-%S>')" "${@: 2}" >> "$logFile"
  else
    builtin echo "$(date '+%Y-%m-%d %H-%M-%S>')" "$@" >> "$logFile"
  fi
}

vercomp() {
  local IFS=.
  local i ver1=($1) ver2=($3)

  # Compare each segment of the version numbers
  for ((i=0; i<${#ver1[@]}; i++)); do
      if [[ -z ${ver2[i]} ]]; then
          ver2[i]=0
      fi

      if ((10#${ver1[i]} > 10#${ver2[i]})); then
          return  0 # Version 1 is greater
      elif ((10#${ver1[i]} < 10#${ver2[i]})); then
          return 2  # Version 2 is greater
      fi
  done
  return 0  # Versions are equal
}

sanity_checks() {
  hvVersion=$(virsh version | grep hypervisor | awk '{print $(NF)}')
  libvVersion=$(virsh version | grep libvirt | awk '{print $(NF)}' | tail -n 1)
  apiVersion=$(virsh version | grep API | awk '{print $(NF)}')

  # Compare qemu version (hvVersion >= 4.2.0)
  vercomp "$hvVersion" ">=" "4.2.0"
  hvStatus=$?

  # Compare libvirt version (libvVersion >= 7.2.0)
  vercomp "$libvVersion" ">=" "7.2.0"
  libvStatus=$?

  if [[ $hvStatus -eq 0 && $libvStatus -eq 0 ]]; then
    log -ne "Success... [ QEMU: $hvVersion Libvirt: $libvVersion apiVersion: $apiVersion ]"
  else
    echo "Failure... Your QEMU version $hvVersion or libvirt version $libvVersion is unsupported. Consider upgrading to the required minimum version of QEMU: 4.2.0 and Libvirt: 7.2.0"
    exit 1
  fi

  log -ne "Environment Sanity Checks successfully passed"
}

### Operation methods ###

get_ceph_uuid_from_path() {
  local fullpath="$1"
  # disk for rbd => rbd:<pool>/<uuid>:mon_host=<monitor_host>...
  # sample: rbd:cloudstack/53d5c355-d726-4d3e-9422-046a503a0b12:mon_host=10.0.1.2...
  local beforeUuid="${fullpath#*/}" # Remove up to first slash after rbd:
  local volUuid="${beforeUuid%%:*}" # Remove everything after colon to get the uuid
  echo ""$volUuid""
}

get_linstor_uuid_from_path() {
  local fullpath="$1"
  # disk for linstor => /dev/drbd/by-res/cs-<uuid>/0
  # sample: /dev/drbd/by-res/cs-53d5c355-d726-4d3e-9422-046a503a0b12/0
  local beforeUuid="${fullpath#/dev/drbd/by-res/}"
  local volUuid="${beforeUuid%%/*}"
  volUuid="${volUuid#cs-}"
  echo "$volUuid"
}

get_linstor_uuid_from_device() {
  local fullpath="$1"
  # VMs started before the /dev/drbd/by-res/ change still reference the raw DRBD
  # device node (e.g. /dev/drbd1098) in their live libvirt XML. Ask udev for the
  # device's symlinks and map it back to the volume UUID via the by-res symlink.
  local link
  for link in $(udevadm info --query=symlink --name="$fullpath" 2>/dev/null || true); do
    if [[ "$link" == drbd/by-res/cs-* ]]; then
      get_linstor_uuid_from_path "/dev/$link"
      return 0
    fi
  done
  # Without a by-res symlink we cannot derive the volume UUID. Falling back to the
  # raw device name would produce a backup that restore cannot find, so fail hard.
  return 1
}

# Globals populated by parse_rbd_opts() for the disk it was last called with.
RBD_IMAGE=""          # "<pool>/<image>"
RBD_ARGS=()           # connection arguments to pass to every rbd invocation
RBD_KEYFILE=""        # temporary cephx keyfile, removed by rbd_cleanup_keyfile
RBD_NEW_ANCHOR_DISKS=()  # the disks this run tried to create the new anchor on, for on_rbd_backup_exit
# Prefix NASBackupProvider names every chain anchor with. Snapshots carrying it belong to this
# tool and no other, which is what makes the stale-anchor sweep safe.
RBD_SNAPSHOT_PREFIX="csbackup-"
# The guest is frozen or paused while the snapshots are taken, so none of the steps in between may
# wait for ever. A TERM/HUP/INT trap releases the guest, and the agent does it for a script it had to
# kill with SIGKILL or lost in a restart, see RBD_GUEST_STATE_FILE.
RBD_GUEST_TIMEOUT=60
RBD_SNAPSHOT_TIMEOUT=120
# Written while the script holds the guest ("frozen" and/or "suspended"), removed once it let go.
# LibvirtTakeBackupCommandWrapper reads it to release a guest of a script it had to kill: an EXIT
# trap does not run on SIGKILL.
RBD_STATE_DIR="/run/csbackup"
RBD_GUEST_STATE_FILE="$RBD_STATE_DIR/%s.guest"
# Held for the whole RBD backup of a VM, so two backups of it (a scheduled one started by a management
# server which just restarted, while the old one still runs here) cannot freeze the guest and share
# the state file at the same time. The kernel drops the lock with the script, even on SIGKILL.
RBD_BACKUP_LOCK_FILE="$RBD_STATE_DIR/%s.lock"

# Let go of a guest this script holds, as its state file says. Run by the TERM/HUP/INT trap, so a
# restart of the agent, which signals the script, does not leave the guest frozen or paused. SIGKILL
# cannot be trapped; the agent then releases the guest from the state file when it starts.
rbd_release_guest() {
  local state_file
  state_file=$(printf "$RBD_GUEST_STATE_FILE" "$VM")
  [[ -f "$state_file" ]] || return 0
  local state
  state=$(cat "$state_file" 2>/dev/null)
  local ok=1
  if [[ "$state" == *suspended* && "$(virsh -c qemu:///system domstate "$VM" 2>/dev/null)" == "paused" ]]; then
    timeout 20 virsh -c qemu:///system resume "$VM" > /dev/null 2>&1 || ok=0
  fi
  if [[ "$state" == *frozen* ]]; then
    timeout 20 virsh -c qemu:///system qemu-agent-command "$VM" '{"execute":"guest-fsfreeze-thaw"}' > /dev/null 2>&1 || true
  fi
  [[ $ok -eq 1 ]] && rm -f "$state_file"
  return 0
}

rbd_cleanup_keyfile() {
  if [[ -n "$RBD_KEYFILE" ]]; then
    rm -f "$RBD_KEYFILE"
    RBD_KEYFILE=""
  fi
}

# Split an RBD disk string produced by KVMPhysicalDisk.RBDStringBuilder into the image name and
# the connection arguments the rbd CLI needs:
#   rbd:<pool>/<image>:mon_host=<h1>\;<h2>:auth_client_required=cephx:id=<user>:key=<secret>:...
# ':' and ';' are backslash-escaped inside mon_host so that option splitting stays unambiguous;
# they are masked before the split and restored afterwards.
parse_rbd_opts() {
  local s="${1#rbd:}"
  s="${s//\\:/$'\x01'}"
  s="${s//\\;/$'\x02'}"
  local -a parts=()
  IFS=':' read -ra parts <<< "$s"

  rbd_cleanup_keyfile
  RBD_IMAGE="${parts[0]}"
  RBD_ARGS=()

  local p monHost="" authId="" authKey=""
  for p in "${parts[@]:1}"; do
    case "$p" in
      mon_host=*) monHost="${p#mon_host=}" ;;
      id=*)       authId="${p#id=}" ;;
      key=*)      authKey="${p#key=}" ;;
    esac
  done
  monHost="${monHost//$'\x01'/:}"   # host\:port  -> host:port
  monHost="${monHost//$'\x02'/,}"   # monitor list -> the comma-separated form rbd -m accepts

  if [[ -n "$monHost" ]]; then
    RBD_ARGS+=(-m "$monHost")
  fi
  if [[ -n "$authId" ]]; then
    RBD_ARGS+=(--id "$authId")
    if [[ -n "$authKey" ]]; then
      RBD_KEYFILE=$(mktemp -t csbackup-ceph.XXXXXX)
      chmod 600 "$RBD_KEYFILE"
      printf '%s' "$authKey" > "$RBD_KEYFILE"
      RBD_ARGS+=(--keyfile "$RBD_KEYFILE")
    fi
  fi
}

# Best-effort removal of snapshot $1 from each of the remaining disk arguments. Used both to roll
# back a half-created anchor and to drop the previous anchor once its delta has been exported.
rbd_remove_snapshots() {
  local snapName="$1"
  shift
  local d
  for d in "$@"; do
    [[ -z "$d" ]] && continue
    parse_rbd_opts "$d"
    if ! rbd "${RBD_ARGS[@]}" snap rm "$RBD_IMAGE@$snapName" >> "$logFile" 2>&1; then
      log -e "cleanup: failed to remove RBD snapshot $RBD_IMAGE@$snapName (non-fatal)"
    fi
  done
  rbd_cleanup_keyfile
}

# Remove every snapshot carrying the backup prefix except $1, across the remaining disk arguments.
# Only snapshots this tool created are ever touched: user and CloudStack volume snapshots do not
# use the prefix.
rbd_sweep_stale_anchors() {
  local keepSnap="$1"
  shift
  local d stale
  for d in "$@"; do
    [[ -z "$d" ]] && continue
    parse_rbd_opts "$d"
    while read -r stale; do
      [[ -z "$stale" || "$stale" == "$keepSnap" ]] && continue
      if ! rbd "${RBD_ARGS[@]}" snap rm "$RBD_IMAGE@$stale" >> "$logFile" 2>&1; then
        log -e "cleanup: failed to remove stale RBD snapshot $RBD_IMAGE@$stale (non-fatal)"
      fi
    done < <(
      rbd "${RBD_ARGS[@]}" snap ls "$RBD_IMAGE" --format json 2>>"$logFile" | python3 -c '
import sys, json
try:
    snaps = json.load(sys.stdin)
except Exception:
    sys.exit(0)
for s in snaps or []:
    name = (s or {}).get("name") or ""
    if name.startswith(sys.argv[1]):
        print(name)
' "$RBD_SNAPSHOT_PREFIX" 2>/dev/null || true
    )
  done
  rbd_cleanup_keyfile
}

# EXIT trap of the RBD backup, armed once the NAS is mounted and cleared once the backup is
# complete. Any exit in between -- an explicit failure, an unexpected error under "set -e", or
# TERM/HUP/INT, as when the agent restarts or kills the script on a timeout -- has to let go of the
# guest, drop the anchor this run created and remove the partial backup before unmounting the NAS,
# or the Instance stays frozen or paused and the NAS stays mounted with half a backup on it.
# SIGKILL cannot be trapped: the agent then releases the guest from the state file, see
# RBD_GUEST_STATE_FILE.
on_rbd_backup_exit() {
  local rc=$?
  trap - EXIT INT TERM HUP
  [[ $rc -ne 0 ]] || rc=1
  rbd_release_guest
  rbd_remove_snapshots "$BITMAP_NEW" "${RBD_NEW_ANCHOR_DISKS[@]}"
  cleanup
  exit $rc
}

rbd_snapshot_exists() {
  local snapName="$1"
  rbd "${RBD_ARGS[@]}" snap ls "$RBD_IMAGE" --format json 2>>"$logFile" | python3 -c '
import sys, json
try:
    snaps = json.load(sys.stdin)
except Exception:
    sys.exit(1)
sys.exit(0 if any((s or {}).get("name") == sys.argv[1] for s in snaps or []) else 1)
' "$snapName"
}

# Incremental backup of Ceph/RBD volumes.
#
# RBD images are raw, so they have nowhere to persist a QEMU dirty bitmap and cannot take part in
# the libvirt-checkpoint scheme backup_running_vm uses. Ceph provides the equivalent natively: an
# `rbd snap` per cycle as the anchor, and `rbd export-diff --from-snap` to stream out exactly the
# extents that changed between two anchors (computed inside Ceph from the image object-map).
#
# Because the snapshot lives in Ceph rather than in the QEMU process, this works identically for
# running and stopped VMs, and survives a live migration of the VM between hosts.
#
# Only the newest anchor is kept on each image: once this run's delta is exported, the parent
# snapshot is removed. A full additionally sweeps every other snapshot carrying the backup prefix,
# so anchors abandoned by a deleted chain, an unassigned offering or a restore cannot accumulate.
backup_rbd_vm() {
  if [[ -z "$DISK_PATHS" ]]; then
    echo "RBD backup mode requires the volume paths (-d|--diskpaths)"
    exit 1
  fi
  if [[ -z "$BITMAP_NEW" ]]; then
    echo "RBD backup mode requires --bitmap-new (the snapshot to create)"
    exit 1
  fi

  if ! command -v rbd > /dev/null 2>&1; then
    echo "RBD backup mode requires the rbd command (ceph-common) on this host"
    exit 1
  fi

  mkdir -p "$RBD_STATE_DIR" || { echo "Failed to create $RBD_STATE_DIR"; exit 1; }
  if command -v flock > /dev/null 2>&1; then
    local lock_file
    lock_file=$(printf "$RBD_BACKUP_LOCK_FILE" "$VM")
    if ! { exec {RBD_LOCK_FD}>"$lock_file"; } 2>/dev/null; then
      log -ne "WARNING: unable to open $lock_file, taking the backup of vm $VM without a lock"
    elif ! flock -n "$RBD_LOCK_FD"; then
      echo "Another backup of vm $VM is already running on this host"
      exit $EXIT_BACKUP_IN_PROGRESS
    fi
  else
    log -ne "WARNING: flock is not installed, taking the backup of vm $VM without a lock"
  fi

  local effective_mode="$MODE"
  case "$effective_mode" in
    full|incremental)
      ;;
    *)
      echo "Mode $effective_mode is not supported by the rbd method"
      cleanup
      exit 1
      ;;
  esac
  local -a disks=()
  IFS=',' read -ra disks <<< "$DISK_PATHS"

  local d
  for d in "${disks[@]}"; do
    if [[ "$d" != rbd:* ]]; then
      echo "RBD backup mode was requested but disk $d is not an RBD volume"
      exit 1
    fi
  done

  # The parent anchor must still be present on EVERY disk. A volume migration or an out-of-band
  # snapshot purge can drop it; fall back to a full rather than letting export-diff fail. Checked
  # before anything is mounted or created so the fallback costs nothing.
  if [[ "$effective_mode" == "incremental" ]]; then
    for d in "${disks[@]}"; do
      parse_rbd_opts "$d"
      if ! rbd_snapshot_exists "$BITMAP_PARENT"; then
        log -e "rbd incremental: parent snapshot $BITMAP_PARENT missing on $RBD_IMAGE - falling back to full"
        echo "INCREMENTAL_FALLBACK=true"
        effective_mode="full"
        break
      fi
    done
    rbd_cleanup_keyfile
  fi

  mount_operation
  trap on_rbd_backup_exit EXIT
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  mkdir -p "$dest" || { echo "Failed to create backup directory $dest"; exit 1; }

  # Freezing the guest filesystems makes the snapshot set filesystem-consistent instead of merely
  # crash-consistent. Only possible while the VM runs and its guest agent answers.
  local guest_state
  guest_state=$(printf "$RBD_GUEST_STATE_FILE" "$VM")
  rm -f "$guest_state"
  local thaw=0
  local freeze_ok=0
  local resume=0
  local vm_state
  vm_state=$(virsh -c qemu:///system domstate "$VM" 2>/dev/null || true)
  if [[ ${QUIESCE} == "true" && "$vm_state" == "running" ]]; then
    # Always thaw after a freeze attempt: a freeze that times out on the host can still
    # complete inside the guest, and nothing else would unfreeze it.
    echo "frozen" >> "$guest_state"
    thaw=1
    if freeze_err=$(qemu_agent_command '{"execute":"guest-fsfreeze-freeze"}' 2>&1 > /dev/null); then
      freeze_ok=1
    else
      log -e "Failed to freeze the filesystem for vm $VM, continuing without quiescing: $freeze_err"
    fi
  fi

  # Without a freeze the snapshots of a VM with several disks are taken one after another while
  # the guest keeps writing, so the set would not be crash consistent. Pausing the VM for the few
  # moments the snapshots take restores that, much as a backup-begin checkpoint does. A single
  # disk needs no pause: one snapshot is already a single point in time.
  if [[ $freeze_ok -eq 0 && "$vm_state" == "running" && ${#disks[@]} -gt 1 ]]; then
    echo "suspended" >> "$guest_state"
    # A suspend which timed out can still complete in libvirt after the client was killed, as a
    # freeze can in the guest, so a resume is attempted whenever a suspend was.
    resume=1
    if ! timeout "$RBD_GUEST_TIMEOUT" virsh -c qemu:///system suspend "$VM" > /dev/null 2>&1; then
      log -ne "WARNING: unable to pause VM $VM, the disk snapshots will not be taken at the same instant"
    fi
  fi

  # Create this cycle's anchor on every disk back to back, so the set is as close to a single
  # point in time for the VM as a whole as Ceph allows.
  # A disk is listed before its snapshot is attempted: one which timed out can still be created
  # by Ceph afterwards, and the exit trap removes the anchor from every disk listed.
  local snap_failed=0
  for d in "${disks[@]}"; do
    parse_rbd_opts "$d"
    RBD_NEW_ANCHOR_DISKS+=("$d")
    if ! timeout "$RBD_SNAPSHOT_TIMEOUT" rbd "${RBD_ARGS[@]}" snap create "$RBD_IMAGE@$BITMAP_NEW" >> "$logFile" 2>&1; then
      log -e "Failed to create RBD snapshot $RBD_IMAGE@$BITMAP_NEW"
      snap_failed=1
      break
    fi
  done
  rbd_cleanup_keyfile

  # Resume before thawing: the guest agent does not answer while the VM is paused. The resume
  # fails on a VM which is not paused, as when the suspend never took effect: only a VM which is
  # still paused afterwards is an error.
  if [[ $resume -eq 1 ]]; then
    if ! timeout "$RBD_GUEST_TIMEOUT" virsh -c qemu:///system resume "$VM" > /dev/null 2>&1 \
        && [[ "$(timeout 20 virsh -c qemu:///system domstate "$VM" 2>/dev/null || true)" == "paused" ]]; then
      echo "Failed to resume vm $VM after taking the disk snapshots"
      exit 1
    fi
  fi

  if [[ $thaw -eq 1 ]] && ! thaw_guest "$freeze_ok"; then
    exit 1
  fi
  rm -f "$guest_state"

  if [[ $snap_failed -eq 1 ]]; then
    echo "Failed to create RBD snapshot $BITMAP_NEW for vm $VM"
    exit 1
  fi

  # Export each disk's delta. A full exports every allocated extent of the image, which replayed
  # into a freshly created image of the same size reproduces it exactly.
  local name="root"
  local volUuid output
  for d in "${disks[@]}"; do
    parse_rbd_opts "$d"
    volUuid=$(get_ceph_uuid_from_path "$d")
    output="$dest/$name.$volUuid.rbddiff"
    if [[ "$effective_mode" == "incremental" ]]; then
      if ! rbd "${RBD_ARGS[@]}" export-diff --from-snap "$BITMAP_PARENT" "$RBD_IMAGE@$BITMAP_NEW" "$output" >> "$logFile" 2>&1; then
        echo "rbd export-diff --from-snap $BITMAP_PARENT failed for $RBD_IMAGE"
        exit 1
      fi
    else
      if ! rbd "${RBD_ARGS[@]}" export-diff "$RBD_IMAGE@$BITMAP_NEW" "$output" >> "$logFile" 2>&1; then
        echo "rbd export-diff failed for $RBD_IMAGE"
        exit 1
      fi
    fi
    name="datadisk"
  done
  rbd_cleanup_keyfile

  # Backup domain information (running VMs only — a stopped VM has no libvirt domain defined).
  if [[ "$vm_state" == "running" ]]; then
    virsh -c qemu:///system dumpxml $VM > $dest/domain-config.xml 2>/dev/null || true
    virsh -c qemu:///system dominfo $VM > $dest/dominfo.xml 2>/dev/null || true
    virsh -c qemu:///system domiflist $VM > $dest/domiflist.xml 2>/dev/null || true
    virsh -c qemu:///system domblklist $VM > $dest/domblklist.xml 2>/dev/null || true
  fi

  sync

  # The parent anchor has served its purpose: its delta is on the NAS and BITMAP_NEW tracks
  # changes from here on. Dropping it keeps exactly one backup snapshot per image.
  if [[ "$effective_mode" == "incremental" && -n "$BITMAP_PARENT" && "$BITMAP_PARENT" != "$BITMAP_NEW" ]]; then
    rbd_remove_snapshots "$BITMAP_PARENT" "${disks[@]}"
  else
    # A full starts a new chain, so every anchor this tool left on the image before it is stale --
    # including ones whose chain was abandoned without a chance to clean up. Sweep them all.
    rbd_sweep_stale_anchors "$BITMAP_NEW" "${disks[@]}"
  fi

  # The backup is complete: the trap must not undo it, what is left is to unmount.
  trap - EXIT INT TERM HUP

  local backup_size
  backup_size=$(du -sb "$dest" 2>>"$logFile" | cut -f1) || { log -ne "WARNING: du failed for $dest, reporting size as 0"; backup_size=0; }
  timeout "$UNMOUNT_TIMEOUT" umount "$mount_point" 2>>"$logFile" || { log "WARNING: umount of $mount_point failed or timed out"; true; }
  rmdir "$mount_point" 2>>"$logFile" || { log "WARNING: rmdir of $mount_point failed"; true; }
  echo "BACKUP_SIZE_TOTAL=$backup_size"
}

qemu_agent_command() {
  local timeout_args=()
  if [[ -n "$QUIESCE_TIMEOUT" ]]; then
    timeout_args=(--timeout "$QUIESCE_TIMEOUT")
  fi
  virsh -c qemu:///system qemu-agent-command "$VM" "${timeout_args[@]}" "$1"
}

guest_fsfreeze_status() {
  local response
  response=$(qemu_agent_command '{"execute":"guest-fsfreeze-status"}' 2>>"$logFile") || return 1
  grep -oE 'thawed|frozen' <<< "$response" | head -n 1
}

guest_agent_connected() {
  local xml
  xml=$(virsh -c qemu:///system dumpxml "$VM" 2>/dev/null) || return 1
  grep -q "name='org.qemu.guest_agent.0' state='connected'" <<< "$xml"
}

# Thaws the guest filesystems. A thaw that times out on the host can still complete in the
# guest, so each failure is checked against guest-fsfreeze-status before retrying. Succeeds
# once the guest reports thawed, or when the freeze failed and the guest agent is not
# connected, which means the freeze never reached the guest.
thaw_guest() {
  local freeze_ok=$1
  local attempt response state
  for ((attempt = 1; attempt <= 3; attempt++)); do
    if response=$(qemu_agent_command '{"execute":"guest-fsfreeze-thaw"}' 2>&1); then
      return 0
    fi
    log -e "Thaw attempt $attempt for vm $VM failed: $response"
    state=$(guest_fsfreeze_status || true)
    if [[ "$state" == "thawed" ]]; then
      log -e "Guest filesystem of vm $VM reports thawed after the failed thaw"
      return 0
    fi
    if [[ -z "$state" && $freeze_ok -eq 0 ]] && ! guest_agent_connected; then
      log -e "Guest agent of vm $VM is not connected, so the failed freeze never reached the guest"
      return 0
    fi
    sleep 5
  done
  echo "Failed to thaw the filesystem for vm $VM, guest filesystem state: ${state:-unknown}: $response"
  return 1
}

# ---------------------------------------------------------------------------
# Content-based backup path (libvirt pull mode).
#
# Used for raw block-device disks such as LINSTOR/DRBD. Those cannot carry QEMU
# persistent dirty bitmaps -- persistence is a qcow2-only feature -- so libvirt
# checkpoints, and with them the push-mode incremental path, are unavailable.
#
# Instead libvirt is asked for a pull-mode backup: it starts an NBD server exposing a
# point-in-time view of each disk, held consistent by copy-before-write into a scratch
# block device per disk, which the agent creates on the VM's primary storage and libvirt
# formats as qcow2. The backup is then derived from that export:
#
#   full         qemu-img convert -> sparse standalone qcow2. Zero detection happens
#                while streaming, so the fully allocated push-mode output and its
#                separate re-convert pass are both avoided.
#   incremental  a qcow2 overlay backed by the NBD export, then a SAFE rebase onto the
#                parent backup. That merges exactly the clusters which differ between
#                export and parent into the overlay, yielding a delta qcow2 backed by the
#                parent -- the same chain shape the push-mode incremental produces, so
#                restore/delete are unchanged.
#
# Unlike a storage-snapshot based diff there is no trailing DRBD metadata to clip: the
# DRBD device, and therefore the NBD export, is already net-sized.
#
# Assumes mount_operation() already ran, so $dest and $mount_point are set.
# ---------------------------------------------------------------------------

# EXIT trap of the pull-mode path, armed once the work dir exists and cleared once the
# backup is complete. Any exit in between -- an explicit failure, an unexpected error under
# "set -e", or SIGINT/SIGTERM/SIGHUP -- has to end the pull job: unlike a push job it never
# finishes on its own, so it would keep the NBD server and the scratch devices busy and
# block every later backup or migration of the VM. cleanup() aborts the job (via
# BACKUP_JOB_ACTIVE) before removing the partial backup. SIGKILL cannot be trapped, so the
# agent wrapper aborts the job itself when the script times out.
on_pull_backup_exit() {
  local rc=$?
  trap - EXIT INT TERM HUP
  [[ $rc -ne 0 ]] || rc=1
  # The NBD socket belongs to the job: only remove it once the job is gone.
  if abort_backup_job; then
    rm -rf "$PULL_WORK_DIR"
  fi
  sp_cleanup_backup_source_disks
  cleanup
  exit $rc
}

backup_running_vm_pull() {
  local effective_mode="$1"

  # Work dir for the NBD socket and the backup XML. 711 lets the qemu process traverse in
  # to the socket.
  local work_dir
  work_dir=$(mktemp -d "$PULL_WORK_PARENT/csbackup-pull.XXXXXX") || {
    echo "Failed to create work directory under $PULL_WORK_PARENT"; cleanup; exit 1;
  }
  chmod 711 "$work_dir"
  PULL_WORK_DIR="$work_dir"
  trap on_pull_backup_exit EXIT
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  local nbd_sock="$work_dir/nbd.sock"
  local backupxml="$work_dir/backup.xml"

  # Snapshot the disk list once so the backup XML and the read-back loop stay in sync.
  local -a disks
  mapfile -t disks < <(
    virsh -c qemu:///system domblklist "$VM" --details 2>/dev/null | awk '$2=="disk"{print $3, $4}'
  )
  if [[ ${#disks[@]} -eq 0 ]]; then
    echo "No disks found for vm $VM"
    exit 1
  fi

  # Copy-before-write saves each guest block overwritten during the backup into the disk's
  # scratch device, at most once per block. The agent sizes each device for the whole disk,
  # so it cannot fill up and pause the VM.
  local -a scratch_devs=()
  IFS=',' read -ra scratch_devs <<< "$SCRATCH_DEVS"
  if [[ ${#scratch_devs[@]} -ne ${#disks[@]} ]]; then
    echo "Pull-mode backup of vm $VM needs one scratch device per disk:" \
      "got ${#scratch_devs[@]} for ${#disks[@]} disks"
    exit 1
  fi
  local scratch_dev
  for scratch_dev in "${scratch_devs[@]}"; do
    if [[ ! -b "$scratch_dev" ]]; then
      echo "Scratch device $scratch_dev for the backup of vm $VM is not a block device"
      exit 1
    fi
  done

  # Resolve each disk's parent backup up front. PARENT_PATHS is comma separated, one entry
  # per volume in the same order as the disk list. Anything missing degrades this run to a
  # full backup rather than failing it, mirroring the push-mode fallback.
  local -a parent_paths_arr=()
  if [[ "$effective_mode" == "incremental" ]]; then
    if [[ -z "$PARENT_PATHS" ]]; then
      log -e "content incremental: no parent paths supplied -- falling back to full"
      echo "INCREMENTAL_FALLBACK=true"
      effective_mode="full"
    else
      IFS=',' read -ra parent_paths_arr <<< "$PARENT_PATHS"
      if [[ ${#parent_paths_arr[@]} -lt ${#disks[@]} ]]; then
        log -e "content incremental: parent path list shorter than disk list -- falling back to full"
        echo "INCREMENTAL_FALLBACK=true"
        effective_mode="full"
      else
        local pp
        for pp in "${parent_paths_arr[@]}"; do
          if [[ ! -f "$mount_point/$pp" ]]; then
            log -e "content incremental: parent $mount_point/$pp missing on NAS -- falling back to full"
            echo "INCREMENTAL_FALLBACK=true"
            effective_mode="full"
            break
          fi
        done
      fi
    fi
  fi

  # Pull-mode backup XML: one NBD export and one scratch device per disk.
  {
    echo "<domainbackup mode='pull'>"
    echo "<server transport='unix' socket='$nbd_sock'/>"
    echo "<disks>"
    local entry idx=0
    for entry in "${disks[@]}"; do
      echo "<disk name='${entry%% *}' backup='yes' type='block' backupmode='full'><scratch dev='${scratch_devs[$idx]}'/></disk>"
      idx=$((idx + 1))
    done
    echo "</disks></domainbackup>"
  } > "$backupxml"

  local thaw=0
  local freeze_ok=0
  if [[ ${QUIESCE} == "true" ]]; then
    # Always thaw after a freeze attempt, see backup_running_vm().
    thaw=1
    if freeze_err=$(qemu_agent_command '{"execute":"guest-fsfreeze-freeze"}' 2>&1 > /dev/null); then
      freeze_ok=1
    else
      log -e "Failed to freeze the filesystem for vm $VM, continuing without quiescing: $freeze_err"
    fi
  fi

  # backup-begin establishes the point-in-time and starts the NBD server.
  local backup_begin=0
  local backup_out
  if backup_out=$(virsh -c qemu:///system backup-begin --domain "$VM" --backupxml "$backupxml" 2>&1); then
    backup_begin=1
    BACKUP_JOB_ACTIVE=1
  fi

  if [[ $thaw -eq 1 ]] && ! thaw_guest "$freeze_ok"; then
    exit 1
  fi

  if [[ $backup_begin -ne 1 ]]; then
    echo "Failed to start pull-mode backup for $VM: $backup_out"
    exit 1
  fi

  # Backup domain information
  virsh -c qemu:///system dumpxml $VM > $dest/domain-config.xml 2>/dev/null
  virsh -c qemu:///system dominfo $VM > $dest/dominfo.xml 2>/dev/null
  virsh -c qemu:///system domiflist $VM > $dest/domiflist.xml 2>/dev/null
  virsh -c qemu:///system domblklist $VM > $dest/domblklist.xml 2>/dev/null

  local name="root"
  local disk_idx=0
  local entry disk fullpath volUuid output export_uri parent_abs parent_rel
  for entry in "${disks[@]}"; do
    disk="${entry%% *}"
    fullpath="${entry#* }"
    if [[ "$fullpath" == /dev/drbd/by-res/* ]]; then
      volUuid=$(get_linstor_uuid_from_path "$fullpath")
    elif [[ "$fullpath" == /dev/drbd[0-9]* ]]; then
      if ! volUuid=$(get_linstor_uuid_from_device "$fullpath"); then
        echo "Failed to resolve LINSTOR volume UUID for $fullpath"
        exit 1
      fi
    else
      volUuid="${fullpath##*/}"
    fi
    output="$dest/$name.$volUuid.qcow2"
    # The export name defaults to the disk target (e.g. vda) and presents raw bytes.
    export_uri="nbd+unix:///$disk?socket=$nbd_sock"

    if [[ "$effective_mode" == "incremental" ]]; then
      parent_abs="$mount_point/${parent_paths_arr[$disk_idx]}"
      parent_rel=$(realpath --relative-to="$dest" "$parent_abs")
      # Overlay over the export, safe-rebase onto the parent to merge the differing
      # clusters in, then a metadata-only rebase to store the parent as a relative path
      # so the chain survives being mounted at a different mount point.
      if ! qemu-img create -f qcow2 -b "$export_uri" -F raw "$output" >> "$logFile" 2> >(cat >&2) \
         || ! qemu-img rebase -b "$parent_abs" -F qcow2 "$output" >> "$logFile" 2> >(cat >&2) \
         || ! qemu-img rebase -u -b "$parent_rel" -F qcow2 "$output" >> "$logFile" 2> >(cat >&2); then
        echo "qemu-img incremental delta failed for $disk -> $output"
        exit 1
      fi
    else
      # Zero detection while streaming gives a sparse qcow2 in a single pass.
      if ! qemu-img convert -f raw -O qcow2 "$export_uri" "$output" >> "$logFile" 2> >(cat >&2); then
        echo "qemu-img convert failed for pull export $disk -> $output"
        exit 1
      fi
    fi
    name="datadisk"
    disk_idx=$((disk_idx + 1))
  done

  # End the pull job. Aborting the active job is how a pull backup finishes (there is no
  # backup-end command): libvirt tears down the NBD server and releases the scratch devices,
  # which the agent then deletes. The data already pulled is a complete backup, so from here
  # on a failure must no longer discard it. Hand EXIT back to the script's own handler.
  trap - INT TERM HUP
  trap on_script_exit EXIT
  if ! abort_backup_job; then
    log -e "warning: failed to end (domjobabort) backup job for $VM"
  fi
  rm -rf "$work_dir"
  sync

  backup_size=$(du -sb "$dest" 2>>"$logFile" | cut -f1) || { log -ne "WARNING: du failed for $dest, reporting size as 0"; backup_size=0; }
  timeout "$UNMOUNT_TIMEOUT" umount "$mount_point" 2>>"$logFile" || { log "WARNING: umount of $mount_point failed or timed out"; true; }
  rmdir "$mount_point" 2>>"$logFile" || { log "WARNING: rmdir of $mount_point failed"; true; }
  echo "BACKUP_SIZE_TOTAL=$backup_size"
}

# StorPool volume name (with the "~globalId" form the storpool/storpool_req CLIs expect) from
# /dev/storpool-byid/<globalId>.
sp_volume_name_from_path() {
  local fullpath="$1"
  local name
  if [[ "$fullpath" == /dev/storpool-byid/* ]]; then
    name="${fullpath#/dev/storpool-byid/}"
    name="~${name%%/*}"
  else
    return 1
  fi
  echo "$name"
}

# Poll for the device node to actually appear after a successful attach: udev creates the
# symlink asynchronously, so a successful "attach" CLI call doesn't guarantee the device path
# is usable yet.
sp_wait_for_device_symlink() {
  local name="$1"
  local devpath="/dev/storpool-byid/${name#\~}"
  local tries=10 i
  for ((i = 0; i < tries; i++)); do
    if [[ -e "$devpath" ]] && [[ "$(blockdev --getsize64 "$devpath" 2>/dev/null || echo 0)" -gt 0 ]]; then
      return 0
    fi
    sleep 0.1
  done
  return 1
}

# A successful attach also waits for the device symlink.
sp_attach_volume() {
  local name="$1"
  storpool -M -B attach volume "$name" here onRemoteAttached export >>"$logFile" 2>&1 && { sp_wait_for_device_symlink "$name"; return $?; }
  return 1
}

sp_api_post() {
  local query="$1" json="$2"
  local key value host="" port="81" token=""
  while IFS='=' read -r key value; do
    case "$key" in
      SP_API_HTTP_HOST) host="$value" ;;
      SP_API_HTTP_PORT) port="$value" ;;
      SP_AUTH_TOKEN) token="$value" ;;
    esac
  done < <(storpool_confget 2>>"$logFile")
  if [[ -z "$host" || -z "$token" ]]; then
    log -ne "StorPool: SP_API_HTTP_HOST or SP_AUTH_TOKEN missing from storpool_confget, cannot call $query"
    return 1
  fi

  local resp
  if ! resp=$(curl -sS --connect-timeout 10 -X POST \
      -H @<(printf 'Authorization: Storpool v1:%s\n' "$token") \
      -H "Content-Type: application/json" -d "$json" \
      "http://$host:$port/ctrl/1.0/$query" 2>>"$logFile"); then
    log -ne "StorPool: API call $query failed, see above for curl output"
    return 1
  fi
  python3 -c '
import sys, json
try:
    resp = json.load(sys.stdin)
except Exception:
    sys.exit(1)
if "error" in resp or "data" not in resp:
    sys.exit(1)
print(json.dumps(resp["data"]))
' <<< "$resp" || {
    log -ne "StorPool: API call $query returned an error: $resp"
    return 1
  }
}

# Deletes $1, force-detaching it first wherever it is still attached (StorPool refuses to delete
# an attached volume). Returns 1, after logging, if the delete failed.
sp_delete_volume() {
  local volume_name="$1"
  if ! sp_api_post "MultiCluster/VolumeDelete/$volume_name" '{"onAttached":"detachForce"}' >/dev/null; then
    log -ne "StorPool: failed to delete volume $volume_name, it must be deleted manually"
    return 1
  fi
}

# Clones $1 (a live StorPool volume path) into a new, point-in-time StorPool volume via the
# VolumeCreate API's baseOn option, attaches it, and echoes the clone's device path. Only called
# once this script's own (fresh, right-here) VM liveness check has already routed to the cold
# path — see backup_stopped_vm.
sp_create_backup_source_disk() {
  local volume_path="$1"
  local base_on
  if ! base_on=$(sp_volume_name_from_path "$volume_path"); then
    echo "Could not resolve a StorPool volume name from path $volume_path to create a backup source volume" >&2
    return 1
  fi

  log -ne "StorPool: creating backup source volume based on $base_on (from $volume_path)"

  local resp
  if ! resp=$(sp_api_post "MultiCluster/VolumeCreate" "{\"baseOn\":\"$base_on\",\"tags\":{\"cs\":\"backup\"}}"); then
    log -ne "StorPool: VolumeCreate baseOn=$base_on failed, see above"
    echo "Could not create a backup source volume based on $base_on" >&2
    return 1
  fi

  local global_id
  global_id=$(python3 -c '
import sys, json
try:
    data = json.load(sys.stdin)
    # The created volume is reported as data.name, in its "~globalId" form.
    gid = (data.get("name") or "").lstrip("~")
except Exception:
    gid = None
if not gid:
    sys.exit(1)
print(gid)
' <<< "$resp" 2>>"$logFile") || {
    log -ne "StorPool: VolumeCreate baseOn=$base_on returned no volume name, response: $resp -- the volume was created but its name could not be parsed; it must be found (tag cs=backup, baseOn=$base_on) and deleted manually to avoid an orphaned volume"
    echo "StorPool did not return a volume name when cloning $base_on for backup" >&2
    return 1
  }

  local clone_path="/dev/storpool-byid/$global_id"
  local clone_name="~$global_id"
  log -ne "StorPool: created backup source volume $clone_name ($clone_path), attaching"
  if ! sp_attach_volume "$clone_name"; then
    log -ne "StorPool: failed to attach backup source volume $clone_name, deleting it"
    sp_delete_volume "$clone_name" || true
    echo "Could not attach backup source volume $clone_path cloned from $base_on" >&2
    return 1
  fi

  # Not registered in SP_CLEANUP_VOLUMES here: the caller always invokes this function via
  # command substitution ($(...)), which runs it in a subshell — any append to the array here
  # would be a mutation of that subshell's own copy and vanish once it exits. The caller must
  # register $clone_name itself right after reading it back from stdout below.
  log -ne "StorPool: backup source volume $clone_name attached at $clone_path, reading from it for this backup"
  echo "$clone_path"
}

sp_delete_backup_source_disk() {
  local clone_name="$1"
  log -ne "StorPool: releasing backup source volume $clone_name"
  sp_delete_volume "$clone_name"
}

# Safety net for any clone not already released by its own per-disk cleanup (e.g. the script
# exiting between creating it and reaching that point). A cleanup here means an earlier step
# didn't run its normal release — worth noticing, so it's logged even though it isn't fatal.
sp_cleanup_backup_source_disks() {
  local clone_name
  for clone_name in "${SP_CLEANUP_VOLUMES[@]:-}"; do
    [[ -z "$clone_name" ]] && continue
    log -ne "StorPool: cleaning up backup source volume $clone_name left over on script exit"
    sp_delete_backup_source_disk "$clone_name" || true
  done
  SP_CLEANUP_VOLUMES=()
}

# The script's only EXIT handler: a second "trap ... EXIT" would replace it, so every cleanup
# that must run on any exit goes here. The pull-mode path swaps in its own handler (which runs
# these cleanups as well) while its job is active, then restores this one.
on_script_exit() {
  sp_cleanup_backup_source_disks
  rbd_cleanup_keyfile
}

backup_running_vm() {
  mount_operation
  mkdir -p "$dest" || { echo "Failed to create backup directory $dest"; exit 1; }

  # Determine effective mode for this run.
  # Legacy callers (no -M argument) get the original full-only behavior with no checkpoint.
  # The Java wrapper (LibvirtTakeBackupCommandWrapper) pre-validates required args before
  # invoking the script; the case below is a defensive fallback for direct invocations.
  local effective_mode="${MODE:-legacy-full}"
  local make_checkpoint=0
  case "$METHOD" in
    qcow2)
      ;;
    content)
      # Raw block-device storage (LINSTOR/DRBD) cannot carry persistent dirty bitmaps,
      # so checkpoints are unavailable. Use the content-based pull-mode path instead.
      case "$effective_mode" in
        full|incremental)
          backup_running_vm_pull "$effective_mode"
          return
          ;;
        *)
          echo "Mode $effective_mode is not supported by the content method"
          cleanup
          exit 1
          ;;
      esac
      ;;
    *)
      echo "Unknown method: $METHOD"
      cleanup
      exit 1
      ;;
  esac
  case "$effective_mode" in
    incremental|full)
      make_checkpoint=1
      ;;
    legacy-full)
      make_checkpoint=0
      ;;
    *)
      echo "Unknown mode: $effective_mode"
      cleanup
      exit 1
      ;;
  esac

  # Incremental needs the parent checkpoint registered with libvirt. CloudStack rebuilds the
  # domain XML on every VM start, wiping libvirt's checkpoint registry while the dirty bitmap
  # persists on the qcow2, so a fresh checkpoint-create fails with "Bitmap already exists".
  # Re-register the parent with --redefine (needs only a name + creationTime) via a minimal
  # synthesized XML. If the parent bitmap is missing from the qcow2 (e.g. after a migration),
  # fall back to a full backup instead of letting backup-begin fail below.
  if [[ "$effective_mode" == "incremental" ]]; then
    # The parent bitmap must be present on EVERY disk, not just one. A snapshot restore or partial
    # migration can wipe it on some disks; require it on all by comparing the disk count to the
    # number of disks that carry it.
    disk_count=$(virsh -c qemu:///system domblklist "$VM" --details 2>/dev/null | awk '$2=="disk"{c++} END{print c+0}')
    # Count per-device (one per inserted.file whose dirty-bitmaps holds the parent), mirroring
    # getVmDiskPathHasFromCheckpointMap(): query-block lists a bitmap under multiple nodes, so raw
    # name matches double-count. "|| echo 0" keeps a no-match from aborting under "set -eo pipefail"
    # before the fallback runs.
    bitmap_count=$(virsh -c qemu:///system qemu-monitor-command "$VM" '{"execute":"query-block"}' 2>/dev/null | python3 -c '
import sys, json
target = sys.argv[1]
try:
    data = json.load(sys.stdin)
except Exception:
    print(0); sys.exit(0)
files = set()
for dev in data.get("return", []) or []:
    inserted = dev.get("inserted") or {}
    f = inserted.get("file")
    if not f:
        continue
    if any((b or {}).get("name") == target for b in (inserted.get("dirty-bitmaps") or [])):
        files.add(f)
print(len(files))
' "$BITMAP_PARENT" 2>/dev/null || echo 0)
    if [[ "$disk_count" -eq 0 || "$bitmap_count" -lt "$disk_count" ]]; then
      log -e "incremental: parent bitmap $BITMAP_PARENT present on $bitmap_count/$disk_count disk(s) — falling back to full"
      echo "INCREMENTAL_FALLBACK=true"
      effective_mode="full"
    fi
  fi

  if [[ "$effective_mode" == "incremental" ]]; then
    if ! virsh -c qemu:///system checkpoint-list "$VM" --name 2>/dev/null | grep -qx "$BITMAP_PARENT"; then
      redefine_xml=$(mktemp)
      printf '<domaincheckpoint><name>%s</name><creationTime>%s</creationTime></domaincheckpoint>' \
        "$BITMAP_PARENT" "$(date +%s)" > "$redefine_xml"
      if virsh -c qemu:///system checkpoint-create "$VM" --xmlfile "$redefine_xml" --redefine > /dev/null 2>&1; then
        rm -f "$redefine_xml" # parent checkpoint re-registered; the incremental can proceed against it
      else
        rm -f "$redefine_xml"
        # Parent checkpoint could not be re-registered — fall back to a full backup in place so
        # the chain restarts cleanly instead of failing. Emit a stdout marker so the wrapper
        # records this backup as a full (incrementalFallback=true).
        log -e "incremental: parent checkpoint $BITMAP_PARENT could not be re-registered — falling back to full"
        echo "INCREMENTAL_FALLBACK=true"
        effective_mode="full"
      fi
    fi
  fi

  # Build backup XML (and matching checkpoint XML when applicable).
  name="root"
  echo "<domainbackup mode='push'>" > $dest/backup.xml
  if [[ "$effective_mode" == "incremental" ]]; then
    echo "<incremental>$BITMAP_PARENT</incremental>" >> $dest/backup.xml
  fi
  echo "<disks>" >> $dest/backup.xml
  if [[ $make_checkpoint -eq 1 ]]; then
    echo "<domaincheckpoint><name>$BITMAP_NEW</name><disks>" > $dest/checkpoint.xml
  fi
  while read -r disk fullpath; do
    if [[ "$fullpath" == /dev/drbd/by-res/* ]]; then
        volUuid=$(get_linstor_uuid_from_path "$fullpath")
    elif [[ "$fullpath" == /dev/drbd[0-9]* ]]; then
        if ! volUuid=$(get_linstor_uuid_from_device "$fullpath"); then
            echo "Failed to resolve LINSTOR volume UUID for $fullpath"
            cleanup
            exit 1
        fi
    else
        volUuid="${fullpath##*/}"
    fi
    if [[ "$effective_mode" == "incremental" ]]; then
      # Incremental disk entry — no backupmode attr, libvirt picks it up from <incremental>.
      echo "<disk name='$disk' backup='yes' type='file'><driver type='qcow2'/><target file='$dest/$name.$volUuid.qcow2' /></disk>" >> $dest/backup.xml
    else
      echo "<disk name='$disk' backup='yes' type='file' backupmode='full'><driver type='qcow2'/><target file='$dest/$name.$volUuid.qcow2' /></disk>" >> $dest/backup.xml
    fi
    if [[ $make_checkpoint -eq 1 ]]; then
      echo "<disk name='$disk'/>" >> $dest/checkpoint.xml
    fi
    name="datadisk"
  done < <(
    virsh -c qemu:///system domblklist "$VM" --details 2>/dev/null | awk '$2=="disk"{print $3, $4}'
  )
  echo "</disks></domainbackup>" >> $dest/backup.xml
  if [[ $make_checkpoint -eq 1 ]]; then
    echo "</disks></domaincheckpoint>" >> $dest/checkpoint.xml
  fi

  local thaw=0
  local freeze_ok=0
  if [[ ${QUIESCE} == "true" ]]; then
    # Always thaw after a freeze attempt: a freeze that times out on the host can still
    # complete inside the guest, and nothing else would unfreeze it.
    thaw=1
    if freeze_err=$(qemu_agent_command '{"execute":"guest-fsfreeze-freeze"}' 2>&1 > /dev/null); then
      freeze_ok=1
    else
      log -e "Failed to freeze the filesystem for vm $VM, continuing without quiescing: $freeze_err"
    fi
  fi

  # Start push backup, atomically registering the new checkpoint when applicable.
  local backup_begin=0
  if [[ $make_checkpoint -eq 1 ]]; then
    # Order matters: redirect stdout to /dev/null first, then merge stderr into stdout.
    # The reversed `2>&1 > /dev/null` form leaves stderr pointing at the original tty.
    if virsh -c qemu:///system backup-begin --domain $VM --backupxml $dest/backup.xml --checkpointxml $dest/checkpoint.xml > /dev/null 2>&1; then
      backup_begin=1;
    fi
  else
    if virsh -c qemu:///system backup-begin --domain $VM --backupxml $dest/backup.xml > /dev/null 2>&1; then
      backup_begin=1;
    fi
  fi
  if [[ $backup_begin -eq 1 ]]; then
    BACKUP_JOB_ACTIVE=1
  fi

  if [[ $thaw -eq 1 ]] && ! thaw_guest "$freeze_ok"; then
    cleanup
    exit 1
  fi

  if [[ $backup_begin -ne 1 ]]; then
    cleanup
    exit 1
  fi

  # Backup domain information
  virsh -c qemu:///system dumpxml $VM > $dest/domain-config.xml 2>/dev/null
  virsh -c qemu:///system dominfo $VM > $dest/dominfo.xml 2>/dev/null
  virsh -c qemu:///system domiflist $VM > $dest/domiflist.xml 2>/dev/null
  virsh -c qemu:///system domblklist $VM > $dest/domblklist.xml 2>/dev/null

  local info query_failures=0
  while true; do
    # A failed query says nothing about the job, so retry before giving up on it.
    if ! info=$(virsh -c qemu:///system domjobinfo $VM --completed --keep-completed 2>&1); then
      log -e "Backup job query $((query_failures + 1)) for vm $VM failed: $info"
      if (( ++query_failures >= 12 )); then
        echo "Unable to query the backup job for vm $VM"
        cleanup
        exit 1
      fi
      sleep 5
      continue
    fi
    query_failures=0
    status=$(awk '/Job type:/ {print $3}' <<< "$info")
    case "$status" in
      Completed)
        BACKUP_JOB_ACTIVE=0
        break ;;
      Failed)
        BACKUP_JOB_ACTIVE=0
        echo "Virsh backup job failed"
        cleanup
        exit 1 ;;
    esac
    sleep 5
  done

  # Sparsify behavior:
  # - For LINSTOR backups (existing): qemu-img convert sparsifies the bloated output.
  # - For INCREMENTAL: rebase the resulting thin qcow2 onto its parent so the chain is self-describing
  #   (so a future restore can flatten without external chain metadata).
  name="root"
  # PARENT_PATHS arrives as a comma-separated list, one entry per VM volume in the same
  # order as DISK_PATHS. Split into a bash array so we can index by disk position.
  local -a parent_paths_arr=()
  if [[ "$effective_mode" == "incremental" && -n "$PARENT_PATHS" ]]; then
    IFS=',' read -ra parent_paths_arr <<< "$PARENT_PATHS"
  fi
  local disk_idx=0
  while read -r disk fullpath; do
    if [[ "$effective_mode" == "incremental" ]]; then
      volUuid="${fullpath##*/}"
      # Pick this disk's specific parent file. Each volume's backup is named after its
      # own UUID, so a single PARENT_PATH would wrongly rebase data disks onto the root
      # parent.
      if [[ $disk_idx -ge ${#parent_paths_arr[@]} ]]; then
        echo "PARENT_PATHS list shorter than DISK_PATHS — missing parent for disk index $disk_idx"
        cleanup
        exit 1
      fi
      local this_parent_rel="${parent_paths_arr[$disk_idx]}"
      local parent_abs="$mount_point/$this_parent_rel"
      if [[ ! -f "$parent_abs" ]]; then
        echo "Parent backup file does not exist on NAS: $parent_abs"
        cleanup
        exit 1
      fi
      local parent_rel
      parent_rel=$(realpath --relative-to="$dest" "$parent_abs")
      if ! qemu-img rebase -u -b "$parent_rel" -F qcow2 "$dest/$name.$volUuid.qcow2" >> "$logFile" 2> >(cat >&2); then
        echo "qemu-img rebase failed for $dest/$name.$volUuid.qcow2 onto $parent_rel"
        cleanup
        exit 1
      fi
      name="datadisk"
      disk_idx=$((disk_idx + 1))
      continue
    fi
    if [[ "$fullpath" == /dev/drbd/by-res/* ]]; then
      volUuid=$(get_linstor_uuid_from_path "$fullpath")
    elif [[ "$fullpath" == /dev/drbd[0-9]* ]]; then
      if ! volUuid=$(get_linstor_uuid_from_device "$fullpath"); then
        echo "Failed to resolve LINSTOR volume UUID for $fullpath"
        cleanup
        exit 1
      fi
    else
      name="datadisk"
      continue
    fi
    if ! qemu-img convert -O qcow2 "$dest/$name.$volUuid.qcow2" "$dest/$name.$volUuid.qcow2.tmp" >> "$logFile" 2> >(cat >&2); then
      echo "qemu-img convert failed for $dest/$name.$volUuid.qcow2"
      cleanup
      exit 1
    fi

    mv "$dest/$name.$volUuid.qcow2.tmp" "$dest/$name.$volUuid.qcow2"
    name="datadisk"
  done < <(
    virsh -c qemu:///system domblklist "$VM" --details 2>/dev/null | awk '$2=="disk"{print $3, $4}'
  )

  rm -f $dest/backup.xml $dest/checkpoint.xml
  sync

  # Free the parent bitmap now that the incremental is written and rebased: its delta is captured
  # here and BITMAP_NEW tracks changes going forward, so it only accrues metadata/IO cost over a
  # long chain. Remove it per-disk with block-dirty-bitmap-remove (a clean free) rather than
  # checkpoint-delete, which would merge its bits into BITMAP_NEW and re-copy backed-up regions.
  # Best-effort: a failure here does not fail the backup, the bitmap is reclaimed on a later run.
  if [[ "$effective_mode" == "incremental" && -n "$BITMAP_PARENT" ]]; then
    while read -r node; do
      [[ -z "$node" ]] && continue
      if ! virsh -c qemu:///system qemu-monitor-command "$VM" \
           "{\"execute\":\"block-dirty-bitmap-remove\",\"arguments\":{\"node\":\"$node\",\"name\":\"$BITMAP_PARENT\"}}" \
           > /dev/null 2>>"$logFile"; then
        log -e "cleanup: failed to remove parent bitmap $BITMAP_PARENT on node $node (non-fatal)"
      fi
    done < <(
      virsh -c qemu:///system qemu-monitor-command "$VM" '{"execute":"query-block"}' 2>/dev/null | python3 -c '
import sys, json
target = sys.argv[1]
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(0)
seen = set()
for dev in data.get("return", []) or []:
    inserted = dev.get("inserted") or {}
    node = inserted.get("node-name")
    if not node or node in seen:
        continue
    if any((b or {}).get("name") == target for b in (inserted.get("dirty-bitmaps") or [])):
        seen.add(node)
        print(node)
' "$BITMAP_PARENT" 2>/dev/null || true
    )
  fi

  # Print statistics (informational only — logged, not parsed; see BACKUP_SIZE_TOTAL below)
  virsh -c qemu:///system domjobinfo $VM --completed >>"$logFile" 2>&1
  backup_size=$(du -sb "$dest" 2>>"$logFile" | cut -f1) || { log -ne "WARNING: du failed for $dest, reporting size as 0"; backup_size=0; }
  timeout "$UNMOUNT_TIMEOUT" umount "$mount_point" 2>>"$logFile" || { log "WARNING: umount of $mount_point failed or timed out"; true; }
  rmdir "$mount_point" 2>>"$logFile" || { log "WARNING: rmdir of $mount_point failed"; true; }
  echo "BACKUP_SIZE_TOTAL=$backup_size"
}

backup_stopped_vm() {
  # Stopped VMs cannot use libvirt's backup-begin (no QEMU process); take a full backup via
  # qemu-img convert. The orchestrator never sends incremental mode for a stopped VM.
  mount_operation
  mkdir -p "$dest" || { echo "Failed to create backup directory $dest"; exit 1; }

  local -a disk_arr=()
  IFS=',' read -ra disk_arr <<< "$DISK_PATHS"
  if [[ ${#disk_arr[@]} -eq 0 ]]; then
    echo "No disk paths given for stopped VM $VM"
    cleanup
    exit 1
  fi

  name="root"
  for disk in "${disk_arr[@]}"; do
    local read_disk="$disk"
    local sp_clone_name=""
    if [[ "$disk" == rbd:* ]]; then
      volUuid=$(get_ceph_uuid_from_path "$disk")
    elif [[ "$disk" == /dev/drbd/by-res/* ]]; then
      volUuid=$(get_linstor_uuid_from_path "$disk")
    elif [[ "$disk" == /dev/drbd[0-9]* ]]; then
      if ! volUuid=$(get_linstor_uuid_from_device "$disk"); then
        echo "Failed to resolve LINSTOR volume UUID for $disk"
        cleanup
        exit 1
      fi
    elif [[ "$disk" == /dev/storpool-byid/* ]]; then
      volUuid="${disk##*/}"
      # Clone before reading, so this backup never depends on (or interferes with) the live
      # volume's attach state — safe even if the VM is started again before this finishes.
      if ! read_disk=$(sp_create_backup_source_disk "$disk"); then
        log -ne "Failed to create a StorPool backup source volume for $disk"
        echo "Failed to create a StorPool backup source volume for $disk"
        cleanup
        exit 1
      fi
      if ! sp_clone_name=$(sp_volume_name_from_path "$read_disk"); then
        log -ne "Failed to resolve the StorPool volume name of backup source volume $read_disk, it must be deleted manually"
        echo "Failed to resolve the StorPool volume name of backup source volume $read_disk"
        cleanup
        exit 1
      fi
      # Register the clone here, in the parent shell, right after the command substitution
      # above returns — sp_create_backup_source_disk cannot do this itself (see its comment).
      SP_CLEANUP_VOLUMES+=("$sp_clone_name")
    else
      volUuid="${disk##*/}"
    fi
    output="$dest/$name.$volUuid.qcow2"
    if ! qemu-img convert -O qcow2 "$read_disk" "$output" >> "$logFile" 2> >(cat >&2); then
      log -ne "qemu-img convert failed for $read_disk $output"
      echo "qemu-img convert failed for $read_disk $output"
      cleanup
      exit 1
    fi
    log -ne "Wrote $output from $read_disk"

    if [[ -n "$sp_clone_name" ]]; then
      # Only drop the clone from SP_CLEANUP_VOLUMES once it's actually deleted — otherwise the
      # EXIT trap's safety net would never see (and retry) a clone left behind by a failed delete.
      if sp_delete_backup_source_disk "$sp_clone_name"; then
        local -a remaining_clones=()
        local tracked_clone
        for tracked_clone in "${SP_CLEANUP_VOLUMES[@]}"; do
          [[ "$tracked_clone" == "$sp_clone_name" ]] || remaining_clones+=("$tracked_clone")
        done
        SP_CLEANUP_VOLUMES=("${remaining_clones[@]}")
      fi
    fi

    # Pre-seed a persistent bitmap on the source disk so the NEXT backup (taken
    # after this VM is started again) can be incremental against the qcow2 we
    # just wrote. Without this, every backup after a stopped-VM backup would
    # fall back to full because no parent bitmap exists on the host yet.
    # Only applies to file-backed qcow2 sources — RBD/LINSTOR/StorPool have their own
    # snapshot mechanisms and qemu-img bitmap is not the right primitive there.
    # bitmap --add should not fail on a file-backed qcow2; if it does, fail the backup so the
    # underlying problem is surfaced rather than silently degrading future backups to full.
    if [[ -n "$BITMAP_NEW" && "$disk" != rbd:* && "$disk" != /dev/drbd/by-res/* && "$disk" != /dev/storpool-byid/* ]]; then
      if ! qemu-img bitmap --add "$disk" "$BITMAP_NEW" 2>>"$logFile"; then
        echo "Failed to pre-seed bitmap $BITMAP_NEW on $disk"
        cleanup
        exit 1
      fi
    fi

    name="datadisk"
  done
  sync

  backup_size=$(du -sb "$dest" 2>>"$logFile" | cut -f1) || { log -ne "WARNING: du failed for $dest, reporting size as 0"; backup_size=0; }
  echo "BACKUP_SIZE_TOTAL=$backup_size"
}

# Remove every backup anchor (csbackup-*) from the RBD disks named by -d. The anchor of a chain is
# only kept to export the next incremental from it, so once the chain is gone - its last backup was
# deleted, or the Instance left its backup offering - the next backup is a full one and the anchor
# only pins the space of the data it still references in the pool.
remove_rbd_anchors() {
  if [[ -z "$DISK_PATHS" ]]; then
    echo "Removing the RBD anchors requires the volume paths (-d|--diskpaths)"
    exit 1
  fi
  local -a disks=()
  local d
  IFS=',' read -ra disks <<< "$DISK_PATHS"
  for d in "${disks[@]}"; do
    # a volume of any other pool type carries no anchor, and is not an rbd image to ask about
    [[ "$d" == rbd:* ]] || continue
    rbd_sweep_stale_anchors "" "$d"
  done
}

delete_backup() {
  mount_operation

  rm -frv $dest
  sync
  umount $mount_point
  rmdir $mount_point
}

get_backup_stats() {
  mount_operation

  echo $mount_point
  df -P $mount_point 2>/dev/null | awk 'NR==2 {print $2, $3}'
  umount $mount_point
  rmdir $mount_point
}

mount_operation() {
  mount_point=$(mktemp -d -t csbackup.XXXXX)
  dest="$mount_point/${BACKUP_DIR}"
  if [ ${NAS_TYPE} == "cifs" ]; then
    MOUNT_OPTS="${MOUNT_OPTS},nobrl"
  fi
  local mount_args=(-t "${NAS_TYPE}" "${NAS_ADDRESS}" "${mount_point}")
  [[ -n "${MOUNT_OPTS}" ]] && mount_args+=(-o "${MOUNT_OPTS}")
  mount "${mount_args[@]}" 2>&1 | tee -a "$logFile"
  if [ "${PIPESTATUS[0]}" -eq 0 ]; then
      log -ne "Successfully mounted ${NAS_TYPE} store"
  else
      echo "Failed to mount ${NAS_TYPE} store"
      exit 1
  fi
}

abort_backup_job() {
  [[ $BACKUP_JOB_ACTIVE -eq 1 ]] || return 0

  # The push backup job writes into $dest until it ends, so it must be gone before the
  # destination is removed or unmounted.
  virsh -c qemu:///system domjobabort "$VM" > /dev/null 2>>"$logFile" || true
  local i info
  for ((i = 0; i < 60; i++)); do
    # Only a successful query reporting no job proves the job has ended.
    if info=$(virsh -c qemu:///system domjobinfo "$VM" 2>>"$logFile") \
        && [[ "$(awk '/Job type:/ {print $3}' <<< "$info")" == "None" ]]; then
      BACKUP_JOB_ACTIVE=0
      return 0
    fi
    sleep 1
  done
  return 1
}

cleanup() {
  local status=0

  rbd_cleanup_keyfile

  # Resume the VM if it was paused during backup to prevent it from
  # remaining indefinitely paused when the backup job fails (e.g. due
  # to storage full or I/O errors on the backup target)
  local vm_state
  vm_state=$(virsh -c qemu:///system domstate "$VM" 2>/dev/null || true)
  if [[ "$vm_state" == "paused" ]]; then
    log -ne "Resuming paused VM $VM during backup cleanup"
    if ! virsh -c qemu:///system resume "$VM" > /dev/null 2>&1; then
      echo "Failed to resume VM $VM"
      status=1
    fi
  fi

  if ! abort_backup_job; then
    echo "Backup job for vm $VM is still running after abort, leaving $dest mounted at $mount_point"
    echo "Backup cleanup failed"
    exit $EXIT_CLEANUP_FAILED
  fi

  rm -rf "$dest" || { echo "Failed to delete $dest"; status=1; }
  umount "$mount_point" || { echo "Failed to unmount $mount_point"; status=1; }
  rmdir "$mount_point" || { echo "Failed to remove mount point $mount_point"; status=1; }

  if [[ $status -ne 0 ]]; then
    echo "Backup cleanup failed"
    exit $EXIT_CLEANUP_FAILED
  fi
}

function usage {
  echo ""
  echo "Usage: $0 -o <operation> -v|--vm <domain name> -t <storage type> -s <storage address> -m <mount options> -p <backup path> -d <disks path> -q|--quiesce <true|false>"
  echo "         [--quiesce-timeout <seconds>]"
  echo "         [-M|--mode <full|incremental>] [--method <qcow2|content|rbd>] [--bitmap-new <name>] [--bitmap-parent <name>] [--parent-paths <p1,p2,...>]"
  echo ""
  echo "Operations: backup, delete, stats, removeanchors"
  echo "  removeanchors           Remove every backup anchor (csbackup-*) from the RBD volumes given with -d|--disks."
  echo "                          Used once a chain is gone, as the next backup is a full one and the anchor would"
  echo "                          only keep the data it references allocated in the pool."
  echo ""
  echo "Incremental backup options (running VMs only; requires QEMU >= 4.2 and libvirt >= 7.2):"
  echo "  -M|--mode full          Take a full backup AND create a checkpoint (--bitmap-new required) for future incrementals."
  echo "  -M|--mode incremental   Take an incremental backup since --bitmap-parent and create new checkpoint --bitmap-new."
  echo "                          Requires --bitmap-parent, --bitmap-new, and --parent-paths (comma-separated list, one"
  echo "                          parent qcow2 path per disk: root.<uuid>.qcow2, datadisk.<uuid>.qcow2, … same order"
  echo "                          as -d|--disks)."
  echo "  --method qcow2                Default. Push-mode backup; incrementals come from QEMU dirty bitmaps."
  echo "  --method content              Libvirt pull-mode backup, for raw block-device storage (LINSTOR/DRBD) which"
  echo "                                cannot carry the persistent dirty bitmaps checkpoints need. A full is written"
  echo "                                as a sparse qcow2; an incremental is a qcow2 overlay on the NBD export,"
  echo "                                safe-rebased onto the parent, keeping only the clusters that differ."
  echo "                                Takes no bitmap names; an incremental requires --parent-paths."
  echo "  --method rbd                  Ceph-native backup of RBD volumes. With -M full, snapshots every volume"
  echo "                                (--bitmap-new) and exports it whole with rbd export-diff; --bitmap-parent,"
  echo "                                if given, names the previous chain's snapshot and is removed once the"
  echo "                                export succeeds. With -M incremental, exports only what changed since"
  echo "                                --bitmap-parent. Requires -d|--disks, and falls back to a full when the"
  echo "                                parent snapshot is missing on any disk."
  echo "  --scratch-devs <d1,d2,...>    Copy-before-write scratch block devices for --method content on a running"
  echo "                                VM, one per disk in the same order as -d|--disks, each large enough for"
  echo "                                the whole disk plus qcow2 metadata. libvirt formats them."
  echo "  Without -M, behaves as legacy full-only backup with no checkpoint creation."
  echo ""
  exit 1
}

while [[ $# -gt 0 ]]; do
  case $1 in
    -o|--operation)
      OP="$2"
      shift
      shift
      ;;
    -v|--vm)
      VM="$2"
      shift
      shift
      ;;
    -t|--type)
      NAS_TYPE="$2"
      shift
      shift
      ;;
    -s|--storage)
      NAS_ADDRESS="$2"
      shift
      shift
      ;;
    -m|--mount)
      MOUNT_OPTS="$2"
      shift
      shift
      ;;
    -p|--path)
      BACKUP_DIR="$2"
      shift
      shift
      ;;
    -q|--quiesce)
      QUIESCE="$2"
      shift
      shift
      ;;
    --quiesce-timeout)
      QUIESCE_TIMEOUT="$2"
      shift
      shift
      ;;
    -d|--diskpaths)
      DISK_PATHS="$2"
      shift
      shift
      ;;
    -M|--mode)
      MODE="$2"
      shift
      shift
      ;;
    --method)
      METHOD="$2"
      shift
      shift
      ;;
    --bitmap-new)
      BITMAP_NEW="$2"
      shift
      shift
      ;;
    --bitmap-parent)
      BITMAP_PARENT="$2"
      shift
      shift
      ;;
    --parent-paths)
      PARENT_PATHS="$2"
      shift
      shift
      ;;
    --scratch-devs)
      SCRATCH_DEVS="$2"
      shift
      shift
      ;;
    -h|--help)
      usage
      shift
      ;;
    *)
      echo "Invalid option: $1"
      usage
      ;;
  esac
done

# The cephx key file is written to /tmp for the lifetime of an rbd call, and StorPool backup
# source volumes live until their disk is copied. cleanup() only runs on the failure paths, so
# leave their removal to the shell as well: every exit from here on drops the key and deletes
# any StorPool clone still registered, including the exits that never reach cleanup.
trap on_script_exit EXIT

# Perform initial environment sanity checks (QEMU/libvirt version).
sanity_checks

if [ "$OP" = "backup" ]; then
  if [[ "$METHOD" == "rbd" ]]; then
    # RBD chains snapshot inside Ceph, so the VM's run state does not change the procedure.
    backup_rbd_vm
  else
    STATE=$(virsh -c qemu:///system list | awk -v vm="$VM" '$2 == vm {print $3}')
    if [ -n "$STATE" ] && [ "$STATE" = "running" ]; then
      backup_running_vm
    else
      backup_stopped_vm
    fi
  fi
elif [ "$OP" = "delete" ]; then
  delete_backup
elif [ "$OP" = "removeanchors" ]; then
  remove_rbd_anchors
elif [ "$OP" = "stats" ]; then
  get_backup_stats
fi
