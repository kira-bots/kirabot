#!/usr/bin/env python3
"""Unit tests for entitlement preservation and path-scoped rcodesign TOML multi-extension signing."""
from __future__ import annotations

import importlib.util
import json
import os
import plistlib
import stat
import tempfile
import tomllib
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "sign-and-install-ios-tailscale.py"


def _load_module():
    spec = importlib.util.spec_from_file_location("sign_and_install_ios_tailscale", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _make_fake_mobileprovision(team_id: str, entitlements: dict) -> bytes:
    plist_bytes = plistlib.dumps(
        {
            "TeamIdentifier": [team_id],
            "Entitlements": entitlements,
        },
        fmt=plistlib.FMT_XML,
    )
    return b"FAKE_CMS_HEADER" + plist_bytes + b"FAKE_CMS_TRAILER"


class SignAndInstallIosTests(unittest.TestCase):
    def setUp(self) -> None:
        self.mod = _load_module()

    def test_build_entitlements_preserves_push_app_groups_and_shared_keychain(self) -> None:
        profile = {
            "TeamIdentifier": ["TEAM123456"],
            "Entitlements": {
                "application-identifier": "TEAM123456.dev.kira.app.debug",
                "get-task-allow": True,
                "aps-environment": "development",
                "com.apple.security.application-groups": ["group.dev.kira.app.debug", "group.*"],
                "keychain-access-groups": [
                    "TEAM123456.*",
                    "$(AppIdentifierPrefix)dev.kira.shared",
                    "TEAM123456.dev.kira.app.debug",
                ],
                "com.apple.developer.associated-domains": ["*", "applinks:links.kira.dev"],
            },
        }
        xml = self.mod._build_entitlements(profile, "dev.kira.app.debug", "TEAM123456")
        parsed = plistlib.loads(xml)
        self.assertEqual(parsed["application-identifier"], "TEAM123456.dev.kira.app.debug")
        self.assertEqual(parsed["aps-environment"], "development")
        self.assertEqual(parsed["com.apple.security.application-groups"], ["group.dev.kira.app.debug"])
        self.assertEqual(
            parsed["keychain-access-groups"],
            ["TEAM123456.dev.kira.app.debug", "TEAM123456.dev.kira.shared"],
        )
        self.assertEqual(parsed["com.apple.developer.associated-domains"], ["applinks:links.kira.dev"])

    def test_build_rcodesign_toml_is_valid_toml_with_path_scoped_extensions(self) -> None:
        toml_text = self.mod._build_rcodesign_toml(
            Path("/tmp/sign/entitlements.plist"),
            {
                "PlugIns/KiraNotificationService.appex": Path("/tmp/sign/entitlements-KiraNotificationService.plist"),
                "PlugIns/KiraShareExtension.appex": Path("/tmp/sign/entitlements-KiraShareExtension.plist"),
            },
        )
        parsed = tomllib.loads(toml_text)
        self.assertEqual(parsed["default"]["sign"]["entitlements_xml_file"], "/tmp/sign/entitlements.plist")
        paths = parsed["default"]["sign"]["path"]
        self.assertEqual(
            paths["PlugIns/KiraNotificationService.appex"]["entitlements_xml_file"],
            "/tmp/sign/entitlements-KiraNotificationService.plist",
        )
        self.assertEqual(
            paths["PlugIns/KiraShareExtension.appex"]["entitlements_xml_file"],
            "/tmp/sign/entitlements-KiraShareExtension.plist",
        )

    def test_sign_app_switches_automatically_between_single_profile_and_multi_extension_toml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            log_file = root / "rcodesign-calls.jsonl"
            fake_rcodesign = bin_dir / "rcodesign"
            fake_rcodesign.write_text(
                "#!/usr/bin/env python3\n"
                "import json, pathlib, sys\n"
                f"log = pathlib.Path({str(log_file)!r})\n"
                "args = sys.argv[1:]\n"
                "toml_snapshot = None\n"
                "if '--config-file' in args:\n"
                "    idx = args.index('--config-file')\n"
                "    toml_snapshot = pathlib.Path(args[idx + 1]).read_text()\n"
                "with log.open('a') as fh:\n"
                "    fh.write(json.dumps({'args': args, 'toml': toml_snapshot}) + '\\n')\n",
                encoding="utf-8",
            )
            fake_rcodesign.chmod(fake_rcodesign.stat().st_mode | stat.S_IEXEC)

            sec_dir = root / "sec"
            sec_dir.mkdir()
            p12 = sec_dir / "dev.p12"
            p12.write_bytes(b"p12")
            pw = sec_dir / "dev.pass"
            pw.write_bytes(b"")

            main_prof = _make_fake_mobileprovision(
                "TEAM123456",
                {
                    "application-identifier": "TEAM123456.dev.kira.app.debug",
                    "get-task-allow": True,
                    "aps-environment": "development",
                    "com.apple.security.application-groups": ["group.dev.kira.app.debug"],
                },
            )
            ent_file = sec_dir / "entitlements.plist"
            ent_file.write_bytes(
                self.mod._build_entitlements(
                    self.mod._extract_profile_plist(main_prof), "dev.kira.app.debug", "TEAM123456"
                )
            )

            # 1. Legacy single-profile bundle (no PlugIns/*.appex)
            app_dir = root / "Kira.app"
            app_dir.mkdir()
            old_path = os.environ.get("PATH", "")
            os.environ["PATH"] = f"{bin_dir}:{old_path}"
            try:
                self.mod._sign_app(app_dir, p12, pw, ent_file, main_prof, expected_team="TEAM123456")
                calls = [json.loads(line) for line in log_file.read_text().splitlines()]
                self.assertEqual(len(calls), 1)
                self.assertIn("--entitlements-xml-file", calls[0]["args"])
                self.assertNotIn("--config-file", calls[0]["args"])

                # 2. Add PlugIns/KiraNotificationService.appex -> auto-switches to path-scoped TOML!
                nse_dir = app_dir / "PlugIns" / "KiraNotificationService.appex"
                nse_dir.mkdir(parents=True)
                (nse_dir / "Info.plist").write_bytes(
                    plistlib.dumps({"CFBundleIdentifier": "dev.kira.app.debug.nse"}, fmt=plistlib.FMT_XML)
                )
                nse_prof = _make_fake_mobileprovision(
                    "TEAM123456",
                    {
                        "application-identifier": "TEAM123456.dev.kira.app.debug.nse",
                        "get-task-allow": True,
                        "com.apple.security.application-groups": ["group.dev.kira.app.debug"],
                        "keychain-access-groups": ["$(AppIdentifierPrefix)dev.kira.shared"],
                    },
                )
                self.mod._sign_app(
                    app_dir,
                    p12,
                    pw,
                    ent_file,
                    main_prof,
                    extension_profiles={"dev.kira.app.debug.nse": nse_prof},
                    expected_team="TEAM123456",
                )
                calls = [json.loads(line) for line in log_file.read_text().splitlines()]
                self.assertEqual(len(calls), 2)
                self.assertIn("--config-file", calls[1]["args"])
                self.assertTrue((nse_dir / "embedded.mobileprovision").is_file())
                parsed_toml = tomllib.loads(calls[1]["toml"])
                self.assertIn("PlugIns/KiraNotificationService.appex", parsed_toml["default"]["sign"]["path"])
            finally:
                os.environ["PATH"] = old_path


if __name__ == "__main__":
    unittest.main()
