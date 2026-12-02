#!/usr/bin/env python3
"""Read-only JVM descriptor compatibility audit for delivered Coop artifacts.

No Java classes are loaded, no compiler is run, and no JAR/source is changed.
Compare a baseline project root against a final project root or an immutable
architecture checkpoint ZIP. Added classes/members/overloads are allowed.
This is a conservative declaration audit, not a proof of behavioral, generic
source, reflection, serialization or inherited-method compatibility.
"""
from __future__ import annotations

import argparse
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import struct
import zipfile


ARTIFACTS = ("jars/coop.jar", "jars/coop-forks.jar", "jars/coop-launcher.jar",
             "browser-launcher/build/coop-browser-bridge.jar")
PUBLIC, PROTECTED, STATIC, FINAL, INTERFACE, ABSTRACT = 0x1, 0x4, 0x8, 0x10, 0x200, 0x400
VISIBLE = PUBLIC | PROTECTED


def sha(data):
    return hashlib.sha256(data).hexdigest()


class Reader:
    def __init__(self, data):
        self.data, self.position = memoryview(data), 0

    def take(self, size):
        end = self.position + size
        if end > len(self.data):
            raise ValueError("Truncated classfile")
        result = self.data[self.position:end]
        self.position = end
        return result

    def u1(self):
        return self.take(1)[0]

    def u2(self):
        return struct.unpack(">H", self.take(2))[0]

    def u4(self):
        return struct.unpack(">I", self.take(4))[0]


def parse_class(data):
    reader = Reader(data)
    if reader.u4() != 0xCAFEBABE:
        raise ValueError("Not a Java classfile")
    reader.u2()
    major = reader.u2()
    count = reader.u2()
    cp = [None] * count
    index = 1
    while index < count:
        tag = reader.u1()
        if tag == 1:
            cp[index] = bytes(reader.take(reader.u2())).decode("utf-8", errors="replace")
        elif tag in (3, 4):
            reader.take(4)
        elif tag in (5, 6):
            reader.take(8)
            index += 1
        elif tag in (7, 8, 16, 19, 20):
            cp[index] = (tag, reader.u2())
        elif tag in (9, 10, 11, 12, 17, 18):
            reader.take(4)
        elif tag == 15:
            reader.take(3)
        else:
            raise ValueError("Unsupported constant-pool tag " + str(tag))
        index += 1

    def class_name(item):
        return cp[cp[item][1]] if item else None

    def attributes():
        result = {}
        for _ in range(reader.u2()):
            name = cp[reader.u2()]
            result[name] = bytes(reader.take(reader.u4()))
        return result

    flags = reader.u2()
    name, superclass = class_name(reader.u2()), class_name(reader.u2())
    interfaces = [class_name(reader.u2()) for _ in range(reader.u2())]

    def members():
        result = {}
        for _ in range(reader.u2()):
            access = reader.u2()
            member_name, descriptor = cp[reader.u2()], cp[reader.u2()]
            attributes()
            result[(member_name, descriptor)] = access
        return result

    fields, methods = members(), members()
    class_attributes = attributes()
    inner_flags, outer_class = None, None
    if "InnerClasses" in class_attributes:
        inner = Reader(class_attributes["InnerClasses"])
        for _ in range(inner.u2()):
            inner_name, outer, unused, access = inner.u2(), inner.u2(), inner.u2(), inner.u2()
            if class_name(inner_name) == name:
                inner_flags, outer_class = access, class_name(outer)
    if reader.position != len(data):
        raise ValueError("Unexpected trailing classfile bytes")
    return {"name": name, "flags": flags, "visibilityFlags": flags if inner_flags is None else inner_flags,
            "outerClass": outer_class, "superclass": superclass, "interfaces": interfaces,
            "major": major, "fields": fields, "methods": methods}


def class_inventory(jar):
    result = {}
    with zipfile.ZipFile(io.BytesIO(jar)) as archive:
        for entry in archive.namelist():
            if entry.startswith("coop/") and entry.endswith(".class"):
                parsed = parse_class(archive.read(entry))
                if parsed["name"] in result:
                    raise ValueError("Duplicate Coop class in JAR: " + parsed["name"])
                result[parsed["name"]] = parsed
    return result


def visibility(flags):
    return "public" if flags & PUBLIC else "protected" if flags & PROTECTED else "private-or-package"


def exported(class_name, inventory, seen=None):
    seen = set() if seen is None else seen
    if class_name in seen or class_name not in inventory:
        return False
    seen.add(class_name)
    entry = inventory[class_name]
    if not entry["visibilityFlags"] & VISIBLE:
        return False
    return entry["outerClass"] is None or exported(entry["outerClass"], inventory, seen)


def compare_inventory(old, new):
    changes, review = [], []
    counts = {"baselineClasses": len(old), "candidateClasses": len(new), "baselinePublicProtectedMembers": 0,
              "retainedPublicProtectedMembers": 0, "addedClasses": len(set(new) - set(old))}
    def changed(class_name, reason, **detail):
        changes.append({"class": class_name.replace("/", "."), "reason": reason,
                        "externallyAccessibleClass": exported(class_name, old), **detail})
    for name, before in sorted(old.items()):
        visible_members = [(kind, key, flags) for kind in ("fields", "methods")
                           for key, flags in before[kind].items() if flags & VISIBLE]
        counts["baselinePublicProtectedMembers"] += len(visible_members)
        after = new.get(name)
        if after is None:
            if visible_members or before["visibilityFlags"] & VISIBLE:
                changed(name, "removed-class", oldPublicProtectedMembers=len(visible_members))
            continue
        if before["visibilityFlags"] & PUBLIC and not after["visibilityFlags"] & PUBLIC:
            changed(name, "class-access-narrowed")
        elif before["visibilityFlags"] & PROTECTED and not after["visibilityFlags"] & VISIBLE:
            changed(name, "class-access-narrowed")
        if bool(before["flags"] & INTERFACE) != bool(after["flags"] & INTERFACE):
            changed(name, "class-interface-kind-changed")
        for flag, reason in ((FINAL, "class-became-final"), (ABSTRACT, "class-became-abstract")):
            if after["flags"] & flag and not before["flags"] & flag:
                changed(name, reason)
        if before["superclass"] != after["superclass"]:
            review.append({"class": name.replace("/", "."), "reason": "superclass-changed",
                           "before": before["superclass"], "after": after["superclass"]})
        removed_interfaces = sorted(set(before["interfaces"]) - set(after["interfaces"]))
        if removed_interfaces:
            review.append({"class": name.replace("/", "."), "reason": "direct-interface-removed",
                           "interfaces": removed_interfaces})
        for kind, key, old_flags in visible_members:
            member, descriptor = key
            detail = {"kind": "constructor" if member == "<init>" else kind[:-1],
                      "member": member, "descriptor": descriptor}
            new_flags = after[kind].get(key)
            if new_flags is None:
                changed(name, "removed-declaration", **detail)
                continue
            counts["retainedPublicProtectedMembers"] += 1
            if (old_flags & PUBLIC and not new_flags & PUBLIC
                    or old_flags & PROTECTED and not new_flags & VISIBLE):
                changed(name, "member-access-narrowed", before=visibility(old_flags),
                        after=visibility(new_flags), **detail)
            if bool(old_flags & STATIC) != bool(new_flags & STATIC):
                changed(name, "member-static-kind-changed", **detail)
            for flag, reason in ((FINAL, "member-became-final"), (ABSTRACT, "member-became-abstract")):
                if new_flags & flag and not old_flags & flag:
                    changed(name, reason, **detail)
    return {**counts, "changes": changes, "hierarchyReview": review,
            "allPublicProtectedDeclarationsRetained": not changes,
            "exportedClassDeclarationsRetained": not any(c["externallyAccessibleClass"] for c in changes)}


def focus_inventory(old, new):
    service = "coop/net/CoopNetService"
    needle = "L" + service + ";"
    def ctors(entry):
        return sorted(descriptor for (name, descriptor), flags in entry.get("methods", {}).items()
                      if name == "<init>" and flags & VISIBLE)
    consumers = []
    for name, entry in sorted(old.items()):
        descriptors = [d for d in ctors(entry) if needle in d]
        if descriptors:
            candidate = ctors(new.get(name, {}))
            consumers.append({"class": name.replace("/", "."), "baselineDescriptors": descriptors,
                              "allRetained": all(d in candidate for d in descriptors),
                              "addedConstructorDescriptors": sorted(set(candidate) - set(ctors(entry)))})
    return {"CoopNetServicePublicProtectedConstructors": ctors(old.get(service, {})),
            "candidateCoopNetServicePublicProtectedConstructors": ctors(new.get(service, {})),
            "constructorsAcceptingConcreteCoopNetService": consumers}


def read_artifacts(root=None, checkpoint=None):
    if checkpoint is None:
        return {name: (root / name).read_bytes() for name in ARTIFACTS}, None
    with zipfile.ZipFile(checkpoint) as archive:
        manifest = json.loads(archive.read("CHECKPOINT.json"))
        result = {}
        for name in ARTIFACTS:
            entry = "binaries/" + name
            data = archive.read(entry)
            if manifest["files"].get(entry) != sha(data):
                raise ValueError("Checkpoint binary checksum mismatch: " + entry)
            result[name] = data
    return result, {"path": str(checkpoint), "sha256": sha(checkpoint.read_bytes()),
                    "stage": manifest.get("stage"), "sourceSha256": manifest.get("sourceSha256"),
                    "archivedArtifactChecksumsVerified": True}


def source_digest(root):
    """Use the gate's policy rather than maintaining a second source-file list."""
    helper = Path(__file__).resolve().with_name("run_architecture_gate.py")
    if not helper.is_file():
        helper = Path(root) / "scripts/run_architecture_gate.py"
    if not helper.is_file():
        raise FileNotFoundError("Canonical source-scope helper is missing: " + str(helper))
    # Importing the sibling module never runs its CLI. Explicit root prevents its
    # own location/default ROOT from changing which project is being observed.
    spec = importlib.util.spec_from_file_location("coop_source_scope_policy", helper)
    policy = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(policy)
    return policy.source_digest(Path(root))


def checker_self_tests():
    """Negative controls ensure a clean audit cannot result from ignoring APIs."""
    model = {"coop/Api": {"name": "coop/Api", "flags": PUBLIC,
             "visibilityFlags": PUBLIC, "outerClass": None, "superclass": "java/lang/Object",
             "interfaces": [], "major": 61,
             "fields": {("state", "I"): PROTECTED},
             "methods": {("<init>", "()V"): PUBLIC, ("work", "(I)V"): PUBLIC}}}
    cases = []
    def case(name, mutate, expected):
        candidate = copy.deepcopy(model)
        mutate(candidate["coop/Api"])
        actual = compare_inventory(model, candidate)["allPublicProtectedDeclarationsRetained"]
        cases.append({"name": name, "passed": actual == expected})
    case("unchanged API accepted", lambda c: None, True)
    case("added overload accepted", lambda c: c["methods"].update({("work", "(J)V"): PUBLIC}), True)
    case("removed public constructor rejected", lambda c: c["methods"].pop(("<init>", "()V")), False)
    case("removed protected field rejected", lambda c: c["fields"].clear(), False)
    case("public access narrowing rejected", lambda c: c["methods"].update({("work", "(I)V"): PROTECTED}), False)
    case("staticness change rejected", lambda c: c["methods"].update({("work", "(I)V"): PUBLIC | STATIC}), False)
    case("new final field rejected", lambda c: c["fields"].update({("state", "I"): PROTECTED | FINAL}), False)
    case("new abstract method rejected", lambda c: c["methods"].update({("work", "(I)V"): PUBLIC | ABSTRACT}), False)
    case("class becoming final rejected", lambda c: c.update(flags=PUBLIC | FINAL), False)
    if not all(case["passed"] for case in cases):
        raise AssertionError("API checker self-tests failed")
    return cases


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-root", type=Path, required=True)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate-root", type=Path)
    target.add_argument("--candidate-checkpoint", type=Path)
    parser.add_argument("--observe-source", type=Path, help="Check gate source digest unchanged while auditing")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    source_before = source_digest(args.observe_source) if args.observe_source else None
    baseline, _ = read_artifacts(root=args.baseline_root)
    candidate, checkpoint = read_artifacts(root=args.candidate_root, checkpoint=args.candidate_checkpoint)
    report = {"audit": "coop-public-protected-jvm-descriptors", "baselineRoot": str(args.baseline_root),
              "candidateRoot": str(args.candidate_root) if args.candidate_root else None,
              "checkpoint": checkpoint, "classScope": "coop/ only; no bundled upstream or game classes",
              "policy": "Conservative declared API retention including nonpublic helper classes; added APIs allowed",
              "limits": ["Does not load classes or verify behavior, generic signatures, constant values or serialization",
                         "Missing declarations moved to a superclass are conservatively reported; no inherited resolution",
                         "Hierarchy changes are reported for review separately from descriptor retention"],
              "artifacts": {}, "checkerSelfTests": checker_self_tests(),
              "nativeGameOrMultiplayerAcceptance": False}
    for name in ARTIFACTS:
        old, new = class_inventory(baseline[name]), class_inventory(candidate[name])
        item = compare_inventory(old, new)
        item.update(baselineSha256=sha(baseline[name]), candidateSha256=sha(candidate[name]),
                    baselineBytes=len(baseline[name]), candidateBytes=len(candidate[name]))
        item["focus"] = focus_inventory(old, new)
        report["artifacts"][name] = item
    report["changes"] = sum(len(item["changes"]) for item in report["artifacts"].values())
    report["allPublicProtectedDeclarationsRetained"] = report["changes"] == 0
    report["exportedClassDeclarationsRetained"] = all(item["exportedClassDeclarationsRetained"]
                                                       for item in report["artifacts"].values())
    report["sourceSha256Before"] = source_before
    report["sourceSha256After"] = source_digest(args.observe_source) if args.observe_source else None
    report["sourceUnchanged"] = report["sourceSha256Before"] == report["sourceSha256After"]
    report["passed"] = report["allPublicProtectedDeclarationsRetained"] and report["sourceUnchanged"]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: report[key] for key in ("passed", "changes", "allPublicProtectedDeclarationsRetained",
                                                  "exportedClassDeclarationsRetained", "sourceUnchanged")}, indent=2))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
