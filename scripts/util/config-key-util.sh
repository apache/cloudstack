#!/usr/bin/env bash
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
set -Eeuo pipefail

SCRIPT_NAME="$(basename "$0")"
DB_PROPS="/etc/cloudstack/management/db.properties"
KEY_FILE="/etc/cloudstack/management/key"
ENC_JAR="/usr/share/cloudstack-common/lib/cloudstack-utils.jar"

ENCRYPTION_ENABLED=false
ENC_VERSION=""
MGMT_SECRET=""
DB_SECRET=""
ARG_FILE=""

log() {
  echo "[INFO] $*" >&2
}

fail() {
  echo "[ERROR] $*" >&2
  exit 1
}

on_error() {
  local exit_code=$?
  echo "[ERROR] Command failed at line $1 with exit code $exit_code" >&2
  exit "$exit_code"
}
trap 'on_error $LINENO' ERR
trap '[[ -z "$ARG_FILE" ]] || rm -f "$ARG_FILE"' EXIT

usage() {
  cat <<EOF
Usage:
  $SCRIPT_NAME view <config-key>
  $SCRIPT_NAME update <config-key> [value]

If value is omitted, it is prompted for, or read from stdin when piped.
Prefer this for sensitive values so that they do not end up in the shell history.

Only the global value of the config key is viewed or updated.

Examples:
  $SCRIPT_NAME view allow.operations.on.users.in.same.account
  $SCRIPT_NAME update allow.operations.on.users.in.same.account false
  $SCRIPT_NAME update ldap.bind.password
EOF
}

require_file() {
  [[ -f "$1" ]] || fail "$1 not found"
}

# Prints the property value, or nothing if it is missing or empty
prop() {
  sed -n "s/^${1//./\\.}=//p" "$DB_PROPS" | tail -n1 | tr -d '\r'
}

required_prop() {
  local value
  value="$(prop "$1")"
  [[ -n "$value" ]] || fail "Property '$1' not found in $DB_PROPS"
  printf '%s' "$value"
}

# Same as prop, but decrypts ENC(...) values with the management server key
decrypted_prop() {
  local value
  value="$(prop "$1")"
  if [[ "$value" == "ENC("*")" ]]; then
    [[ "$ENCRYPTION_ENABLED" == true ]] || fail "Property '$1' is encrypted but db.cloud.encryption.type is not set"
    value="${value#ENC(}"
    run_encryptor decrypt "${value%)}" "$MGMT_SECRET" ""
  else
    printf '%s' "$value"
  fi
}

sql_escape() {
  printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e "s/'/''/g"
}

java_arg() {
  local arg="$1"
  arg="${arg//\\/\\\\}"
  arg="${arg//\"/\\\"}"
  arg="${arg//$'\n'/\\n}"
  printf '"%s"\n' "$arg"
}

# Arguments are passed using a java argument file to keep secrets out of the process list
run_encryptor() {
  local operation="$1"
  local input="$2"
  local password="$3"
  local version="$4"
  local status=0

  ARG_FILE="$(mktemp)"
  {
    java_arg "com.cloud.utils.crypt.EncryptionCLI"
    [[ "$operation" != "decrypt" ]] || java_arg "--decrypt"
    java_arg "--input=$input"
    java_arg "--password=$password"
    [[ -z "$version" ]] || java_arg "--encryptorversion=$version"
  } > "$ARG_FILE"
  java -classpath "$ENC_JAR" "@$ARG_FILE" || status=$?
  rm -f "$ARG_FILE"
  ARG_FILE=""
  return "$status"
}

mysql_exec() {
  MYSQL_PWD="$DB_PASS" mysql \
    --batch \
    --raw \
    --skip-column-names \
    --default-character-set=utf8 \
    -h "$DB_HOST" \
    -P "$DB_PORT" \
    -u "$DB_USER" \
    "$DB_NAME" <<< "$1"
}

config_query() {
  mysql_exec "SELECT $1 FROM configuration WHERE name='$(sql_escape "$2")' LIMIT 1;"
}

load_mgmt_secret() {
  local encryption_type
  encryption_type="$(prop db.cloud.encryption.type)"

  case "$encryption_type" in
    ""|none)
      log "Database encryption is not enabled"
      return
      ;;
    file)
      require_file "$KEY_FILE"
      MGMT_SECRET="$(head -n1 "$KEY_FILE" | tr -d '\r\n')"
      ;;
    env|web)
      MGMT_SECRET="${CLOUD_SECRET_KEY:-}"
      [[ -n "$MGMT_SECRET" ]] || fail "Set CLOUD_SECRET_KEY to the management server key for encryption type '$encryption_type'"
      ;;
    *)
      fail "Invalid db.cloud.encryption.type '$encryption_type' in $DB_PROPS"
      ;;
  esac
  [[ -n "$MGMT_SECRET" ]] || fail "Management server key is empty"
  require_file "$ENC_JAR"
  ENCRYPTION_ENABLED=true
}

load_db_context() {
  require_file "$DB_PROPS"

  DB_USER="$(required_prop db.cloud.username)"
  DB_HOST="$(required_prop db.cloud.host)"
  DB_PORT="$(required_prop db.cloud.port)"
  DB_NAME="$(required_prop db.cloud.name)"

  load_mgmt_secret
  if [[ "$ENCRYPTION_ENABLED" == true ]]; then
    ENC_VERSION="$(prop db.cloud.encryptor.version)"
    DB_SECRET="$(decrypted_prop db.cloud.encrypt.secret)"
    [[ -n "$DB_SECRET" ]] || fail "db.cloud.encrypt.secret is empty in $DB_PROPS"
    log "Using encryptor version: ${ENC_VERSION:-default}"
  fi
  DB_PASS="$(decrypted_prop db.cloud.password)"

  log "Connecting to database '$DB_NAME' on ${DB_HOST}:${DB_PORT} as user '$DB_USER'"
}

is_encrypted_category() {
  [[ "$ENCRYPTION_ENABLED" == true && ( "$1" == "Hidden" || "$1" == "Secure" ) ]]
}

get_category() {
  local category
  category="$(config_query category "$1")"
  [[ -n "$category" ]] || fail "Config key '$1' not found"
  printf '%s' "$category"
}

view_config() {
  local config_name="$1"
  local category
  local value
  local default_value

  category="$(get_category "$config_name")"
  default_value="$(config_query "IFNULL(default_value, 'NULL')" "$config_name")"

  if [[ "$(config_query "value IS NULL" "$config_name")" == "1" ]]; then
    value="NULL (default value is used)"
  else
    value="$(config_query value "$config_name")"
    if [[ -n "$value" ]] && is_encrypted_category "$category"; then
      value="$(run_encryptor decrypt "$value" "$DB_SECRET" "$ENC_VERSION")"
    fi
  fi

  echo "Config key: $config_name"
  echo "Category: $category"
  echo "Value: $value"
  echo "Default value: $default_value"
}

read_new_value() {
  local value=""
  if [[ -t 0 ]]; then
    read -rsp "New value: " value
    echo >&2
  else
    value="$(cat)"
  fi
  printf '%s' "$value"
}

update_config() {
  local config_name="$1"
  local value="$2"
  local category
  local stored_as="plain"

  category="$(get_category "$config_name")"

  if [[ -n "$value" ]] && is_encrypted_category "$category"; then
    value="$(run_encryptor encrypt "$value" "$DB_SECRET" "$ENC_VERSION")"
    [[ -n "$value" ]] || fail "Encryption returned empty value"
    stored_as="encrypted"
  fi

  mysql_exec "UPDATE configuration SET value='$(sql_escape "$value")' WHERE name='$(sql_escape "$config_name")';"
  [[ "$(config_query value "$config_name")" == "$value" ]] || fail "Verification failed after update"

  echo "Updated config key: $config_name"
  echo "Category: $category"
  echo "Stored as: $stored_as"
  log "Restart the management server(s) if the config key is not dynamic"
}

main() {
  local action="${1:-}"
  local new_value

  umask 077

  case "$action" in
    ""|-h|--help)
      usage
      ;;
    view)
      [[ $# -eq 2 ]] || fail "Usage: $SCRIPT_NAME view <config-key>"
      load_db_context
      view_config "$2"
      ;;
    update)
      [[ $# -eq 2 || $# -eq 3 ]] || fail "Usage: $SCRIPT_NAME update <config-key> [value]"
      if [[ $# -eq 3 ]]; then
        new_value="$3"
      else
        new_value="$(read_new_value)"
      fi
      load_db_context
      update_config "$2" "$new_value"
      ;;
    *)
      fail "Unknown action '$action'. Use 'view' or 'update'."
      ;;
  esac
}

main "$@"
