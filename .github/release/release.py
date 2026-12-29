"""Keel release entry point. Preview and dry-run are entirely offline."""

import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import sys

from plan import Release, configured_selection, plan, require
from services import GitHub, check_catalogs, modrinth, multipart, request

LIVE = ("preflight", "github", "modrinth", "curseforge")


class Report:
    def __init__(self, action, tag):
        self.title = f"Keel {tag} / {action}"
        self.rows = []
        self.current = "validation"

    def record(self, name, status, link=""):
        self.rows.append((name, status, link))
        print(status, name, link, flush=True)

    def finish(self):
        counts = Counter(row[1] for row in self.rows)
        lines = [f"## {self.title}", "", " · ".join(f"{n} {key}" for key, n in counts.items()),
                 "", "| File | Status | Details |", "|---|---|---|"]
        for name, status, link in self.rows:
            details = f"[Open]({link})" if link.startswith("https://") else link.replace("|", "/")[:300]
            lines.append(f"| {name} | {status} | {details} |")
        if os.getenv("GITHUB_STEP_SUMMARY"):
            with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as out:
                print("\n".join(lines), file=out)


def live_config(action, tag):
    env = os.environ
    require(env.get("KEEL_PUBLISH") == "true" and env.get("GITHUB_EVENT_NAME") == "push"
            and env.get("GITHUB_REF") == "refs/tags/" + tag and env.get("GITHUB_ACTIONS") == "true",
            "Publication requires an enabled GitHub tag push")
    project = env.get("MODRINTH_PROJECT_ID", "")
    curse_id = env.get("CURSEFORGE_PROJECT_ID", "")
    require(re.fullmatch("[a-zA-Z0-9]+", project), "Set MODRINTH_PROJECT_ID")
    require(re.fullmatch("[1-9][0-9]*", curse_id), "Set CURSEFORGE_PROJECT_ID")
    services = ("github", "modrinth", "curseforge") if action == "preflight" else (action,)
    for service in services:
        key = service.upper() + "_TOKEN"
        require(env.get(key, "").strip(), f"Missing {key}")
    repo = env["GITHUB_REPOSITORY"]
    commit = request("github", f"https://api.github.com/repos/{repo}/commits/refs/tags/{tag}")
    require(commit["sha"] == env["GITHUB_SHA"], "Tag moved after the workflow started")
    return project, curse_id


def simulate(action, release, jars, directory, destination, report):
    entries = []
    for jar in jars:
        report.current = jar.filename
        meta = jar.metadata(release, "MODRINTH_PROJECT_ID")
        if action == "dry-run":
            data = (directory / jar.filename).read_bytes()
            for field, service in (("data", "modrinth"), ("metadata", "curseforge")):
                multipart(field, meta[service], jar.filename, data)
        entries.append(meta)
        report.record(jar.filename, "verified" if action == "dry-run" else "planned")
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps({
        "mode": action, "tag": release.tag, "channel": release.channel,
        "published": 0, "artifacts": entries,
    }, indent=2, ensure_ascii=False) + "\n")
    print(f"{len(jars)} targets, 0 uploads. Plan: {destination}")


def run(args, report):
    repo = os.getenv("GITHUB_REPOSITORY", "TechCat-Team/Keel")
    release = Release.read(args.tag, Path("CHANGELOG.md").read_text(), repo)
    if args.action == "validate":
        print(release.version)
        return
    # Workflow jobs consume the frozen build manifest, never a mutable repository variable.
    selection = args.only
    if selection is None:
        selection = "" if args.targets else configured_selection(release.version)
    targets = args.targets or Path("build/release/targets.txt")
    jars = plan(release, targets.read_text(), selection,
                None if args.action == "preview" else args.directory)
    if args.targets and args.only is None and args.action != "preview":
        require({jar.filename for jar in jars} == {file.name for file in args.directory.glob("*.jar")},
                "Bundle files do not match the selected targets")
    if args.action not in LIVE:
        simulate(args.action, release, jars, args.directory, args.output, report)
        return
    project, curse_id = live_config(args.action, release.tag)
    github = GitHub(repo, release, jars, project, curse_id)
    if args.action == "preflight":
        check_catalogs(jars, project)
        report.record(f"{len(jars)} files", "verified")
    elif args.action == "github":
        github.publish(args.directory, report)
    elif args.action == "modrinth":
        require(not github.open()["draft"], "GitHub publication is incomplete")
        modrinth(release, jars, args.directory, project, report)
    else:
        github.curseforge(args.directory, report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("validate", "preview", "dry-run", *LIVE))
    parser.add_argument("--tag", required=True)
    parser.add_argument("--only")
    parser.add_argument("--targets", type=Path)
    parser.add_argument("--directory", type=Path, default=Path("build/bundles"))
    parser.add_argument("--output", type=Path, default=Path("build/release/plan.json"))
    args = parser.parse_args()
    report = Report(args.action, args.tag)
    try:
        run(args, report)
    except Exception as error:
        if args.action == "validate":
            print(error, file=sys.stderr)
        else:
            report.record(report.current, "failed", str(error))
        return 1
    finally:
        if args.action != "validate":
            report.finish()
    return 0


if __name__ == "__main__":
    sys.exit(main())
