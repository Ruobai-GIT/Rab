"""Check run-bound portrait landing geometry without network access or rendering.

Usage: python -B check-portrait-landing.py RUN REVISION
       python -B check-portrait-landing.py --self-test
Writes RUN/portrait-landing-check.json only after every required check passes.
Geometry and controlled-clock samples do not establish pixel acceptance or FPS.
"""
from pathlib import Path
import argparse
import csv
from copy import deepcopy
import hashlib
import importlib.util
import io
import json
import re
import sys
import zipfile

if not __debug__:
    raise RuntimeError("Motion evidence verification requires Python assertions.")

BASE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("portrait_cloud_binding", BASE / "check-overview-chrome.py")
cloud = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cloud)
SCHEMA = 1
REPORT = "portrait-landing-check.json"
LANDING = "device-info/motion-pinch-landing.csv"
REFERENCE = "device-info/motion-reference-pinch-landing.csv"
GEOMETRY = tuple(prefix + axis for prefix in ("visible_", "tile_")
                 for axis in ("left", "top", "width", "height"))
COLUMNS = ("stage", "index", "progress", "left", "top", "width", "height", *GEOMETRY)
REFERENCE_COLUMNS = ("stage", "index", "progress", *GEOMETRY)
ARTIFACTS = {"29": "m0-test-results-api29_x86_64_no_multi_profile",
             "35": "m0-test-results-api35_x86_64_full_suite",
             "36": "m0-test-results-api36_x86_64_ps16k"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def rect(row, prefix):
    x, y, w, h = (cloud.number(row, prefix + axis) for axis in ("left", "top", "width", "height"))
    require(w > 0 and h > 0, "Empty " + prefix + "geometry")
    return x, y, x + w, y + h


def edge_error(a, b):
    return max(abs(x - y) for x, y in zip(a, b))


def validate_landing(raw, animated, reference=False):
    reader = csv.DictReader(io.StringIO(raw.decode("utf-8-sig")))
    columns = REFERENCE_COLUMNS if reference else COLUMNS
    require(reader.fieldnames == list(columns), "Landing CSV lacks the current visible/tile schema")
    rows = list(reader)
    require(rows and all(set(row) == set(columns) and all(v is not None for v in row.values())
                         for row in rows), "Malformed landing CSV")
    expected = [("held", 0), ("zero-time-release", 0)]
    expected += [("release-frame", index) for index in range(1, 29)] + [("final-card", 29)]
    labels = [(row["stage"], cloud.number(row, "index")) for row in rows]
    if animated:
        require(labels == expected, "Incomplete, duplicate or reordered landing samples")
    else:
        # No-animation evidence needs the held geometry and parked card, not
        # artificial intermediate frames. Validate optional samples if present.
        require(labels[0] == ("held", 0) and labels[-1] == ("final-card", 29),
                "No-animation evidence lacks held or final geometry")
        positions = [expected.index(label) if label in expected else -1 for label in labels]
        require(all(a < b for a, b in zip(positions, positions[1:])),
                "Unknown, duplicate or reordered no-animation samples")
    for row in rows:
        require(0 <= cloud.number(row, "progress") <= 1, "Landing progress outside 0..1")
        rect(row, "visible_")
        rect(row, "tile_")
        if not reference:
            rect(row, "")
    held, released, final = rows[0], rows[1], rows[-1]
    require(cloud.number(final, "progress") == 1, "Final card is not parked")
    final_visible, final_tile = rect(final, "visible_"), rect(final, "tile_")
    # A scrolled terminal card can be clipped, but its full preview must keep
    # the held page aspect. Only the visible slice may be shorter.
    source_prefix = "visible_" if reference else ""
    page_ratio = cloud.number(held, source_prefix + "height") / cloud.number(held, source_prefix + "width")
    require(page_ratio > 1, "Expected an upright portrait page")
    ratio_error = abs(cloud.number(final, "tile_height") - cloud.number(final, "tile_width") * page_ratio)
    require(ratio_error <= 1, "Final preview compresses or stretches the held page")
    require(final_visible[0] >= final_tile[0] - 2 and final_visible[1] >= final_tile[1] - 2
            and final_visible[2] <= final_tile[2] + 2 and final_visible[3] <= final_tile[3] + 2,
            "Final visible card escapes its full tile")
    require(abs(final_visible[0] - final_tile[0]) <= 2 and abs(final_visible[2] - final_tile[2]) <= 2,
            "Final visible card width differs from its tile")
    tile_error = max(edge_error(rect(row, "tile_"), final_tile) for row in rows)
    require(tile_error <= 1, "Destination tile moved during the sampled release")
    frames = [row for row in rows if row["stage"] == "release-frame"]
    if animated:
        require(cloud.number(frames[-1], "progress") == 1, "Sampled release did not reach its terminal card")
    terminal = [row for row in rows[1:] if cloud.number(row, "progress") == 1]
    terminal_error = max(edge_error(rect(row, "visible_"), final_visible) for row in terminal)
    require(terminal_error <= 2, "Parked visible card changes between samples")
    result = {"rows": len(rows), "csvSha256": hashlib.sha256(raw).hexdigest(),
              "pageHeightPerWidth": page_ratio, "finalTileAspectErrorPx": ratio_error,
              "maxTileEdgeDriftPx": tile_error, "maxParkedEdgeErrorPx": terminal_error,
              "finalVisibleBounds": final_visible, "finalTileBounds": final_tile}
    if animated:
        held_visible, release_visible = rect(held, "visible_"), rect(released, "visible_")
        zero_error = edge_error(held_visible, release_visible)
        require(zero_error <= 2, "Release changes visible geometry at zero elapsed time")
        if not reference:
            require(edge_error(rect(held, ""), rect(released, "")) <= 2,
                    "Release changes full document geometry at zero elapsed time")
        ratio = cloud.number(held, "visible_width") / cloud.number(final, "visible_width")
        require(.80 <= ratio <= .90, "Held preview must be about .80-.90 of its final width")
        moving = [row for row in frames if 0 < cloud.number(row, "progress") < 1]
        require(len(moving) >= 3, "Missing animated landing samples")
        require(any(cloud.number(row, "visible_width") > cloud.number(held, "visible_width") * 1.08
                    for row in moving), "Release lacks an intermediate enlargement")
        progress = [cloud.number(row, "progress") for row in rows[:-1]]
        require(all(b >= a - .001 for a, b in zip(progress, progress[1:])),
                "Committed landing progress reverses")
        contact_error = edge_error(rect(moving[-1], "visible_"), final_visible)
        require(contact_error <= 2, "Live visible edges do not contact the final card before handoff")
        result.update(intermediateRows=len(moving), heldWidthToCard=ratio,
                      zeroTimeMaxEdgeErrorPx=zero_error, landingMaxEdgeErrorPx=contact_error)
    return result


def validate_run(run_id, revision, run, acceptance):
    require(re.fullmatch(r"[a-f0-9]{40}", revision) is not None, "Expected a full revision")
    require(type(run["id"]) is int and run["id"] == int(run_id), "Run identity differs")
    require(run["head_sha"] == acceptance["revision"] == revision, "Expected revision differs")
    require(run["head_repository"]["full_name"] == "Ruobai-GIT/Rab", "Unexpected repository")
    require(run["event"] == "workflow_dispatch", "Unexpected workflow event")
    require(set(acceptance["suites"]) == set(ARTIFACTS), "All three API suites are required")
    modes = {suite["animation"] for suite in acceptance["suites"].values()}
    require(all(type(suite["animation"]) is bool for suite in acceptance["suites"].values())
            and len(modes) == 1, "Mixed or invalid animation modes")
    animated = modes.pop()
    require(run["path"] == ".github/workflows/" + ("m0.yml" if animated else "emulator-rerun.yml"),
            "Workflow does not match its animation mode")
    return animated


def inspect(run_id, revision, write=True, quiet=False):
    run_id = str(run_id)
    require(run_id.isdigit(), "RUN must contain digits only")
    root = BASE / run_id
    run, acceptance = cloud.read(root / "run.json"), cloud.read(root / "acceptance-rab.json")
    records = cloud.read(root / "artifacts.json")
    animated = validate_run(run_id, revision, run, acceptance)
    suites = {}
    for level, suite in acceptance["suites"].items():
        selected = [record for record in records if record["digest"] == suite["artifact"]]
        require(len(selected) == 1, "Expected exactly one accepted artifact")
        record = selected[0]
        # Reuse the chrome gate's successful workflow/revision binding. The
        # accepted suite digest selects the record, rather than the filename.
        cloud.validate_binding(run_id, run, acceptance, record)
        require(record["name"] == ARTIFACTS[level], "Selected artifact API differs")
        require(type(record["id"]) is int and record["id"] > 0, "Invalid selected artifact ID")
        require(record["workflow_run"]["head_branch"] == "feat/safari-ui", "Artifact branch differs")
        require(re.fullmatch(r"sha256:[a-f0-9]{64}", record["digest"]) is not None, "Invalid artifact digest")
        archive = root / (record["name"] + ".zip")
        require(archive.stat().st_size == record["size_in_bytes"], "Selected ZIP size differs")
        with archive.open("rb") as stream:
            require("sha256:" + hashlib.file_digest(stream, "sha256").hexdigest() == record["digest"],
                    "Selected ZIP digest differs")
        item = {"animated": animated, "artifactId": record["id"], "artifactName": record["name"],
                "artifactDigest": record["digest"]}
        with zipfile.ZipFile(archive) as source:
            require(len(source.namelist()) == len(set(source.namelist())), "Duplicate ZIP member")
            summary = json.loads(source.read("suite-summary.json"))
            require(summary["result"] == "PASS" and summary["failureCount"] == 0, "Raw suite did not pass")
            if level == "35":
                for name in (LANDING, REFERENCE) if animated else (LANDING,):
                    require(0 < source.getinfo(name).file_size <= 1024 * 1024, "Invalid landing CSV size")
                    item["referenceLanding" if name == REFERENCE else "landing"] = validate_landing(
                        source.read(name), animated, reference=name == REFERENCE)
        suites[level] = item
    result = {"schema": SCHEMA, "run": int(run_id), "revision": revision, "result": "PASS", "suites": suites,
              "limits": "Controlled-clock geometry only; screenshots still require visual review. No FPS or physical-device claim."}
    result = json.loads(json.dumps(result))
    if write:
        (root / REPORT).write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")
    if not quiet:
        print(json.dumps(result, indent=2))
    return result


def self_test():
    checks = 0

    def rejected(action):
        nonlocal checks
        try:
            action()
        except (AssertionError, ValueError, KeyError, TypeError):
            checks += 1
        else:
            raise AssertionError("Invalid portrait landing fixture accepted")

    def fixture(animated=True, reference=False):
        columns = REFERENCE_COLUMNS if reference else COLUMNS
        rows = []
        for stage, index in [("held", 0), ("zero-time-release", 0),
                             *[("release-frame", i) for i in range(1, 29)], ("final-card", 29)]:
            progress = .84 if stage == "held" or (animated and stage == "zero-time-release") else 1.0
            width = 85.0 if progress < 1 else 100.0
            if animated and stage == "release-frame" and index < 20:
                progress, width = .84 + .16 * index / 20, 85 + 15 * index / 19
            row = dict(stage=stage, index=str(index), progress=str(progress),
                       visible_left="10", visible_top="20", visible_width=str(width), visible_height=str(width * 2),
                       tile_left="10", tile_top="20", tile_width="100", tile_height="200")
            if not reference:
                row.update(left="10", top="20", width=str(width), height=str(width * 2))
            rows.append(row)
        return columns, rows

    def encoded(columns, rows):
        stream = io.StringIO()
        writer = csv.DictWriter(stream, fieldnames=columns, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
        return stream.getvalue().encode("utf8")

    for animated, reference in ((True, False), (True, True), (False, False)):
        columns, rows = fixture(animated, reference)
        validate_landing(encoded(columns, rows), animated, reference)
        checks += 1
    columns, rows = fixture(False)
    validate_landing(encoded(columns, [rows[0], rows[-1]]), False)
    checks += 1
    columns, rows = fixture()
    for row in rows:
        if row["stage"] == "final-card" or (row["stage"] == "release-frame" and int(row["index"]) >= 19):
            row["visible_height"] = "190"
    validate_landing(encoded(columns, rows), True)
    checks += 1
    columns, original = fixture()
    for index, key, value in ((0, "visible_width", "NaN"), (1, "visible_left", "30"),
                               (-2, "visible_top", "30"), (20, "visible_top", "30"), (-1, "tile_height", "100"),
                               (-1, "progress", ".99"), (5, "tile_left", "30")):
        rows = deepcopy(original)
        rows[index][key] = value
        rejected(lambda rows=rows: validate_landing(encoded(columns, rows), True))
    rows = deepcopy(original)
    for row in rows:
        if row["stage"] == "release-frame" and float(row["progress"]) < 1:
            row["visible_width"] = "85"
    rejected(lambda: validate_landing(encoded(columns, rows), True))
    rejected(lambda: validate_landing(encoded(columns[:7], [{k: row[k] for k in columns[:7]} for row in original]), True))
    rejected(lambda: validate_landing(encoded(columns, original[:-1]), True))
    run = {"id": 123, "status": "completed", "conclusion": "success", "head_sha": "a" * 40,
           "head_branch": "feat/safari-ui", "head_repository": {"full_name": "Ruobai-GIT/Rab"},
           "event": "workflow_dispatch", "path": ".github/workflows/m0.yml"}
    acceptance = {"run": 123, "revision": "a" * 40, "suites": {k: {"animation": True} for k in ARTIFACTS}}
    record = {"workflow_run": {"id": 123, "head_sha": "a" * 40}}
    validate_run("123", "a" * 40, run, acceptance)
    cloud.validate_binding("123", run, acceptance, record)
    checks += 1
    failed = deepcopy(run)
    failed["conclusion"] = "failure"
    rejected(lambda: cloud.validate_binding("123", failed, acceptance, record))
    wrong = deepcopy(record)
    wrong["workflow_run"]["head_sha"] = "b" * 40
    rejected(lambda: cloud.validate_binding("123", run, acceptance, wrong))
    rejected(lambda: validate_run("123", "b" * 40, run, acceptance))
    mixed = deepcopy(acceptance)
    mixed["suites"]["29"]["animation"] = False
    rejected(lambda: validate_run("123", "a" * 40, run, mixed))
    print("Synthetic portrait landing checks PASS", checks)


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    else:
        parser = argparse.ArgumentParser(description=__doc__)
        parser.add_argument("run")
        parser.add_argument("revision")
        args = parser.parse_args()
        inspect(args.run, args.revision)
