#!/usr/bin/env python3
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

"""
Merge CycloneDX JSON SBOMs into one SBOM for a release artifact.

The source release is a single artifact, and ATR pairs exactly one SBOM with it,
so the SBOMs of its parts (Java, UI, marvin) are merged into one document whose
subject is the release itself. Each part's own subject becomes a component that
the release depends on, and its components and dependency graph are kept as they
are. Where two parts use the same bom-ref for different components, the refs of
the later part are prefixed with its label so that no reference is ambiguous.

Usage:
    merge_sboms.py --name apache-cloudstack --version 24.0.0.0 \\
        --output out.cdx.json java=java.cdx.json ui=ui.cdx.json ...
"""

import argparse
import copy
import datetime
import json
import sys
import uuid

SPEC_VERSION = "1.6"
SUPPLIER = {"name": "The Apache Software Foundation", "url": ["https://www.apache.org/"]}


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--name", required=True, help="name of the release artifact's subject component")
    parser.add_argument("--version", required=True, help="release version")
    parser.add_argument("--output", required=True, help="file to write the merged SBOM to")
    parser.add_argument("parts", nargs="+", metavar="LABEL=FILE", help="SBOMs to merge, each with a short label")
    args = parser.parse_args(argv)
    parts = []
    for part in args.parts:
        label, sep, path = part.partition("=")
        if not sep or not label or not path:
            parser.error("parts must be given as LABEL=FILE, not '%s'" % part)
        parts.append((label, path))
    return args, parts


def load_bom(path):
    with open(path, encoding="utf-8") as f:
        bom = json.load(f)
    if bom.get("bomFormat") != "CycloneDX":
        raise ValueError("%s is not a CycloneDX JSON SBOM" % path)
    if bom.get("specVersion") != SPEC_VERSION:
        raise ValueError("%s uses CycloneDX %s, expected %s" % (path, bom.get("specVersion"), SPEC_VERSION))
    return bom


def walk_components(components):
    for component in components or []:
        yield component
        yield from walk_components(component.get("components"))


def part_components(bom, label, name, version, dependencies):
    """The part's subject followed by its own components, as one top-level list."""
    subject = bom.get("metadata", {}).get("component")
    components = list(bom.get("components") or [])
    if subject is None:
        subject = synthesized_subject(components, label, name, version, dependencies)
    else:
        subject = copy.deepcopy(subject)
    components.insert(0, subject)
    return subject, components


def synthesized_subject(components, label, name, version, dependencies):
    """
    Stand in for the subject of a part whose SBOM names none, such as an SBOM of a Python
    environment, so that the part still hangs off the release. It depends on the part's
    top-level components: those that no other component of the part depends on.
    """
    ref = "pkg:generic/%s-%s@%s" % (name, label, version)
    depended_on = {child for dependency in dependencies for child in dependency.get("dependsOn", [])}
    top_level = [c["bom-ref"] for c in components if c.get("bom-ref") and c["bom-ref"] not in depended_on]
    dependencies.append({"ref": ref, "dependsOn": top_level})
    return {
        "type": "application",
        "bom-ref": ref,
        "supplier": SUPPLIER,
        "name": "%s-%s" % (name, label),
        "version": version,
        "purl": ref,
    }


def rename_refs(components, dependencies, prefix):
    """Prefix every bom-ref of one part, in its components and in its dependency graph."""
    def renamed(ref):
        return "%s:%s" % (prefix, ref)

    for component in walk_components(components):
        if "bom-ref" in component:
            component["bom-ref"] = renamed(component["bom-ref"])
    for dependency in dependencies:
        dependency["ref"] = renamed(dependency["ref"])
        if "dependsOn" in dependency:
            dependency["dependsOn"] = [renamed(ref) for ref in dependency["dependsOn"]]
        if "provides" in dependency:
            dependency["provides"] = [renamed(ref) for ref in dependency["provides"]]


def has_conflicting_refs(components, known):
    for component in walk_components(components):
        ref = component.get("bom-ref")
        if ref is not None and ref in known and known[ref] != component:
            return True
    return False


def merge_dependencies(merged, part_dependencies):
    """Add one part's dependency graph, keeping a single entry per ref with the union of its edges."""
    by_ref = {dependency["ref"]: dependency for dependency in merged}
    for dependency in part_dependencies:
        existing = by_ref.get(dependency["ref"])
        if existing is None:
            merged.append(dependency)
            by_ref[dependency["ref"]] = dependency
            continue
        for key in ("dependsOn", "provides"):
            refs = existing.get(key, []) + [ref for ref in dependency.get(key, []) if ref not in existing.get(key, [])]
            if refs:
                existing[key] = refs


def merge_tools(merged_tools, bom):
    tools = bom.get("metadata", {}).get("tools")
    if isinstance(tools, dict):
        for kind in ("components", "services"):
            for tool in tools.get(kind, []):
                if tool not in merged_tools[kind]:
                    merged_tools[kind].append(tool)


def merge(name, version, parts):
    root_ref = "pkg:generic/%s@%s" % (name, version)
    subject = {
        "type": "application",
        "bom-ref": root_ref,
        "supplier": SUPPLIER,
        "name": name,
        "version": version,
        "description": "Source release of %s %s" % (name, version),
        "licenses": [{"license": {"id": "Apache-2.0"}}],
        "purl": root_ref,
    }
    tools = {"components": [], "services": []}
    known = {}
    components = []
    dependencies = []
    part_refs = []

    for label, path in parts:
        bom = load_bom(path)
        part_dependencies = copy.deepcopy(bom.get("dependencies") or [])
        part_subject, part_list = part_components(bom, label, name, version, part_dependencies)
        if has_conflicting_refs(part_list, known):
            rename_refs(part_list, part_dependencies, label)
        for component in part_list:
            ref = component.get("bom-ref")
            if ref is not None and ref in known:
                continue
            components.append(component)
        for component in walk_components(part_list):
            if component.get("bom-ref") is not None:
                known.setdefault(component["bom-ref"], component)
        merge_dependencies(dependencies, part_dependencies)
        if part_subject.get("bom-ref") is not None:
            part_refs.append(part_subject["bom-ref"])
        merge_tools(tools, bom)

    dependencies.insert(0, {"ref": root_ref, "dependsOn": part_refs})
    return {
        "bomFormat": "CycloneDX",
        "specVersion": SPEC_VERSION,
        "serialNumber": "urn:uuid:%s" % uuid.uuid4(),
        "version": 1,
        "metadata": {
            "timestamp": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "tools": {kind: entries for kind, entries in tools.items() if entries},
            "supplier": SUPPLIER,
            "component": subject,
        },
        "components": components,
        "dependencies": dependencies,
    }


def main(argv):
    args, parts = parse_args(argv)
    merged = merge(args.name, args.version, parts)
    with open(args.output, "w", encoding="utf-8") as f:
        json.dump(merged, f, indent=2)
        f.write("\n")
    print("wrote %s: %d components from %d SBOMs" % (args.output, len(merged["components"]), len(parts)))


if __name__ == "__main__":
    main(sys.argv[1:])
