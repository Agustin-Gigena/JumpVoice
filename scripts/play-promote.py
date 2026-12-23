#!/usr/bin/env python3
"""Promote an already uploaded Google Play version to another track.

The script reads the current tracks, selects the newest source release (or an
explicit version code), and only updates the target track when its latest
version code is older.
"""

import argparse
import json
import os
import sys
from urllib.parse import quote

import requests
from google.auth.transport.requests import Request
from google.oauth2 import service_account


API = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{package}"
SCOPES = ["https://www.googleapis.com/auth/androidpublisher"]


def fail(message: str) -> None:
    print(f"error: {message}", file=sys.stderr)
    sys.exit(1)


def release_versions(track: dict) -> list[int]:
    versions: list[int] = []
    for release in track.get("releases", []):
        for version in release.get("versionCodes", []):
            try:
                versions.append(int(version))
            except (TypeError, ValueError):
                continue
    return versions


def find_release(track: dict, version_code: int | None) -> tuple[int, dict] | None:
    candidates: list[tuple[int, dict]] = []
    for release in track.get("releases", []):
        versions = []
        for version in release.get("versionCodes", []):
            try:
                versions.append(int(version))
            except (TypeError, ValueError):
                continue
        if not versions:
            continue
        latest = max(versions)
        if version_code is not None and version_code not in versions:
            continue
        candidates.append((latest, release))
    if not candidates:
        return None
    return max(candidates, key=lambda item: item[0])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", default="com.agustingigena.jumpvoice")
    parser.add_argument("--source-track", required=True)
    parser.add_argument("--target-track", required=True)
    parser.add_argument("--version-code", type=int)
    parser.add_argument(
        "--status",
        choices=["completed", "draft", "halted", "inProgress"],
        default="completed",
    )
    args = parser.parse_args()

    raw_credentials = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON")
    if not raw_credentials:
        fail("PLAY_SERVICE_ACCOUNT_JSON is not set")
    try:
        credentials_info = json.loads(raw_credentials)
    except json.JSONDecodeError as exc:
        fail(f"PLAY_SERVICE_ACCOUNT_JSON is not valid JSON: {exc}")

    credentials = service_account.Credentials.from_service_account_info(
        credentials_info, scopes=SCOPES
    )
    credentials.refresh(Request())
    session = requests.Session()
    session.headers["Authorization"] = f"Bearer {credentials.token}"

    base = API.format(package=quote(args.package, safe="."))
    edit_response = session.post(f"{base}/edits", timeout=30)
    if edit_response.status_code >= 400:
        fail(f"create edit failed ({edit_response.status_code}): {edit_response.text}")
    edit_id = edit_response.json()["id"]
    committed = False

    try:
        tracks_response = session.get(f"{base}/edits/{edit_id}/tracks", timeout=30)
        if tracks_response.status_code >= 400:
            fail(
                f"list tracks failed ({tracks_response.status_code}): "
                f"{tracks_response.text}"
            )
        tracks = {track.get("track"): track for track in tracks_response.json().get("tracks", [])}
        source_track = tracks.get(args.source_track)
        if source_track is None:
            fail(f"source track '{args.source_track}' was not found")
        source = find_release(source_track, args.version_code)
        if source is None:
            suffix = f" with versionCode {args.version_code}" if args.version_code else ""
            fail(f"no release found in '{args.source_track}'{suffix}")

        source_version, source_release = source
        target_track = tracks.get(args.target_track, {})
        target_versions = release_versions(target_track)
        target_version = max(target_versions) if target_versions else None
        if target_version is not None and target_version >= source_version:
            print(
                f"{args.target_track} already has versionCode {target_version} "
                f">= {source_version}; nothing to promote"
            )
            return

        release = {
            "name": source_release.get("name") or f"v{source_version}",
            "versionCodes": [str(source_version)],
            "status": args.status,
        }
        if source_release.get("releaseNotes"):
            release["releaseNotes"] = source_release["releaseNotes"]

        target_path = quote(args.target_track, safe="")
        update_response = session.put(
            f"{base}/edits/{edit_id}/tracks/{target_path}",
            json={"track": args.target_track, "releases": [release]},
            timeout=30,
        )
        if update_response.status_code >= 400:
            fail(
                f"update track '{args.target_track}' failed "
                f"({update_response.status_code}): {update_response.text}"
            )
        commit_response = session.post(f"{base}/edits/{edit_id}:commit", timeout=30)
        if commit_response.status_code >= 400:
            fail(
                f"commit edit failed ({commit_response.status_code}): "
                f"{commit_response.text}"
            )
        committed = True
        print(
            f"promoted versionCode {source_version} from "
            f"{args.source_track} to {args.target_track} "
            f"(previous versionCode: {target_version})"
        )
    finally:
        if not committed:
            session.delete(f"{base}/edits/{edit_id}", timeout=30)


if __name__ == "__main__":
    main()
