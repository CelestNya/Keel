"""Plan CI separately from release advice. Test-only edits still need their builds."""

import json
import os
import re
import subprocess
import sys

from scope import OUTPUT, git


def changes(base):
    if not re.fullmatch(r"[0-9a-f]{40}", base) or base == "0" * 40:
        return []
    try:
        diff = git("diff", "--no-renames", "--name-only", "-z", base, "HEAD", "--")
    except (subprocess.CalledProcessError, UnicodeError):
        return []
    return [path for path in diff.split("\0") if path]


def documentation(path):
    if "/" not in path:
        return path.endswith(".md")
    # The mod icon is generated from this SVG for every loader.
    return (path.startswith("docs/") and path != "docs/keel.svg"
            and path.endswith((".md", ".csv", ".svg", ".jpg", ".webp")))


def platform_input(path):
    return re.fullmatch(r"platform/(modern|legacy)/(?:versions/([^/]+)/gradle\.properties"
                        r"|src/(fabric|forge|neoforge)/.+)", path)


def targets(paths, catalog):
    selected = set()
    for path in paths:
        if documentation(path):
            continue
        match = platform_input(path)
        if not match:
            return []
        controller, version, source = match.groups()
        # Some NeoForge targets compile the Forge source set. Trust Gradle's catalog.
        affected = {name for name, info in catalog.items() if info["controller"] == controller
                    and (name == version if version else info["source"] == source)}
        if not affected:
            return []
        selected.update(affected)
    return sorted(selected)


def api(path):
    output = subprocess.check_output(["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/{path}"],
                                     timeout=15)
    return json.loads(output)


def verified_merge(base, tree):
    """Only reuse a successful PR run for this exact merge base, PR tip and tested tree."""
    try:
        parents = git("show", "-s", "--format=%P", "HEAD").split()
        if len(parents) != 2 or parents[0] != base:
            return None
        runs = api(f"actions/workflows/ci.yml/runs?event=pull_request&head_sha={parents[1]}"
                   "&per_page=1")["workflow_runs"]
        if not runs:
            return None
        run = runs[0]
        if run["head_sha"] != parents[1] or run["event"] != "pull_request" or run["conclusion"] != "success":
            return None
        jobs = api(f"actions/runs/{run['id']}/jobs")["jobs"]
        passed = {job["name"]: job for job in jobs if job["conclusion"] == "success"}
        required = {"release-tests", "Gradle build", "Rust (ubuntu-latest)", "Rust (windows-latest)",
                    "Rust (macos-latest)"}
        if required <= passed.keys() and any(
                step["name"] == f"Build tree {tree} from {base}" and step["conclusion"] == "success"
                for step in passed["Gradle build"]["steps"]):
            return run["html_url"]
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError, IndexError):
        print("Could not verify prior PR checks. Running fresh checks.")
    return None


def plan(event, base, paths, tree):
    if event not in ("pull_request", "push") or not paths:
        return "full", "Full build requested or change range unavailable."
    code = [path for path in paths if not documentation(path)]
    if not code:
        return "docs", "Documentation only. Checking the diff and automation tests."
    if event == "push" and not any(path.startswith(".github/") for path in code):
        run = verified_merge(base, tree)
        if run:
            return "reuse", f"Identical merge tree already passed [PR CI]({run})."
    if all(platform_input(path) for path in code):
        return "targeted", "Building shared Java modules and affected Minecraft targets."
    return "full", "Building all Minecraft targets."


def summary(message):
    print(message, flush=True)
    if os.getenv("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as out:
            print(message, file=out)


def build(base):
    gradle = "gradlew.bat" if os.name == "nt" else "./gradlew"
    if os.getenv("MODE") == "targeted":
        subprocess.run([gradle, "--configure-on-demand", ":releaseTargets"], check=True)
        catalog = json.loads((OUTPUT / "catalog.json").read_text())
        names = targets(changes(base), catalog)
        if names:
            summary(f"Building {len(names)} of {len(catalog)} targets: " + ", ".join(names))
            tasks = [f":platform:{catalog[name]['controller']}:{name}:build" for name in names]
            subprocess.run([gradle, "--configure-on-demand", ":build", ":java:core:build", ":java:netty:build",
                            "-Pkeel.targets=" + ",".join(names), *tasks], check=True)
            return
        summary("Target resolution was inconclusive. Building the full matrix.")
    subprocess.run([gradle, "build", ":releaseTargets"], check=True)


if __name__ == "__main__":
    base = os.getenv("BASE", "")
    if sys.argv[1:] == ["plan"]:
        tree = git("rev-parse", "HEAD^{tree}").strip()
        mode, message = plan(os.environ["GITHUB_EVENT_NAME"], base, changes(base), tree)
        summary(message)
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
            print(f"mode={mode}\ntree={tree}", file=out)
    elif sys.argv[1:] == ["build"]:
        build(base)
    else:
        raise SystemExit("Usage: ci.py plan|build")
