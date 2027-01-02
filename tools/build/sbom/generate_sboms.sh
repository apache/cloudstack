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

# Generates the CycloneDX SBOM of a CloudStack source tree: the Java modules, the UI and
# marvin each get their own SBOM, and these are merged into one SBOM for the source release.

set -euo pipefail

CYCLONEDX_NPM_VERSION=6.0.1
CYCLONEDX_PY_VERSION=7.5.0
SPEC_VERSION=1.6
MAVEN_ARGS=${SBOM_MAVEN_ARGS:--Dnoredist}

scriptdir=$(cd "$(dirname "$0")" && pwd)
sourcedir=
version=
output=
partsdir=

usage() {
    cat <<END
usage: $0 -s source-dir -v version -o output-file [-p parts-dir] [-h]
  -s the CloudStack source tree, for instance an extracted source release
  -v the release version, recorded as the version of the merged SBOM's subject
  -o the file to write the merged SBOM to, conventionally <artifact>.cdx.json
  -p also keep the Java, UI and marvin SBOMs in this directory
  -h show this help

Needs mvn, node 20.18 or later with npm, and python3 with venv.
SBOM_MAVEN_ARGS replaces the Maven options (default: -Dnoredist).
END
}

while getopts s:v:o:p:h opt; do
    case "$opt" in
        s) sourcedir="$OPTARG" ;;
        v) version="$OPTARG" ;;
        o) output="$OPTARG" ;;
        p) partsdir="$OPTARG" ;;
        h) usage; exit 0 ;;
        *) usage >&2; exit 1 ;;
    esac
done

if [ -z "$sourcedir" ] || [ -z "$version" ] || [ -z "$output" ]; then
    usage >&2
    exit 1
fi

require_tools() {
    local missing=0
    for tool in mvn node npm python3; do
        if ! command -v "$tool" > /dev/null; then
            echo "generate_sboms: $tool is required but not found" >&2
            missing=1
        fi
    done
    if [ "$missing" -ne 0 ]; then
        exit 1
    fi
    if ! node -e 'const [a, b] = process.versions.node.split(".").map(Number); process.exit(a > 20 || (a === 20 && b >= 18) ? 0 : 1)'; then
        echo "generate_sboms: node 20.18 or later is required, found $(node --version)" >&2
        exit 1
    fi
}

java_sbom() {
    echo "generate_sboms: Java SBOM"
    # shellcheck disable=SC2086
    (cd "$sourcedir" && mvn -B -ntp -q $MAVEN_ARGS -Psbom validate)
    cp "$sourcedir/target/ACS.sbom.json" "$workdir/java.cdx.json"
}

ui_sbom() {
    echo "generate_sboms: UI SBOM"
    npm install --no-save --no-audit --no-fund --ignore-scripts --loglevel=error \
        --prefix "$workdir/cyclonedx-npm" "@cyclonedx/cyclonedx-npm@$CYCLONEDX_NPM_VERSION"
    "$workdir/cyclonedx-npm/node_modules/.bin/cyclonedx-npm" --package-lock-only --omit dev \
        --spec-version "$SPEC_VERSION" --output-format JSON --output-file "$workdir/ui.cdx.json" \
        "$sourcedir/ui/package.json"
}

marvin_requirements() {
    python3 - "$sourcedir/tools/marvin/setup.py" <<'END'
import ast
import sys

tree = ast.parse(open(sys.argv[1]).read())
for node in ast.walk(tree):
    if isinstance(node, ast.Call) and getattr(node.func, "id", None) == "setup":
        for keyword in node.keywords:
            if keyword.arg == "install_requires":
                for element in keyword.value.elts:
                    print(element.value)
END
}

marvin_sbom() {
    echo "generate_sboms: marvin SBOM"
    marvin_requirements > "$workdir/marvin-requirements.txt"
    python3 -m venv "$workdir/marvin-venv"
    "$workdir/marvin-venv/bin/pip" install --quiet --disable-pip-version-check -r "$workdir/marvin-requirements.txt"
    "$workdir/sbom-venv/bin/cyclonedx-py" environment --spec-version "$SPEC_VERSION" --output-format JSON \
        --output-file "$workdir/marvin.cdx.json" "$workdir/marvin-venv/bin/python"
}

validate_sbom() {
    "$workdir/sbom-venv/bin/python" - "$1" "$SPEC_VERSION" <<'END'
import sys

from cyclonedx.schema import SchemaVersion
from cyclonedx.validation.json import JsonStrictValidator

with open(sys.argv[1], encoding="utf-8") as f:
    error = JsonStrictValidator(SchemaVersion.from_version(sys.argv[2])).validate_str(f.read())
if error is not None:
    sys.exit("generate_sboms: %s is not a valid CycloneDX %s SBOM: %s" % (sys.argv[1], sys.argv[2], error))
END
}

require_tools
sourcedir=$(cd "$sourcedir" && pwd)
workdir=$(mktemp -d)
trap 'rm -rf "$workdir"' EXIT

python3 -m venv "$workdir/sbom-venv"
"$workdir/sbom-venv/bin/pip" install --quiet --disable-pip-version-check "cyclonedx-bom==$CYCLONEDX_PY_VERSION"

java_sbom
ui_sbom
marvin_sbom

python3 "$scriptdir/merge_sboms.py" --name apache-cloudstack --version "$version" --output "$output" \
    java="$workdir/java.cdx.json" ui="$workdir/ui.cdx.json" marvin="$workdir/marvin.cdx.json"
validate_sbom "$output"

if [ -n "$partsdir" ]; then
    mkdir -p "$partsdir"
    cp "$workdir/java.cdx.json" "$workdir/ui.cdx.json" "$workdir/marvin.cdx.json" "$partsdir/"
fi
