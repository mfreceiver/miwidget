#!/usr/bin/env python3
"""Self-tests for gate checks in scripts/check_lib.py (runs inside scripts/check.sh)."""

from __future__ import annotations

import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

from check_lib import (
    _parse_properties,
    check_secrets_and_hygiene,
    check_source_dependencies,
    scan_secret_text,
    verify_junit_dir,
    verify_sarif_baseline,
)


class GateSelfTest(unittest.TestCase):

    def _init_git_repo(self, root: Path) -> None:
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "config", "user.email", "test@example.com"], cwd=root, check=True)
        subprocess.run(["git", "config", "user.name", "Test"], cwd=root, check=True)

    def _check_app_kt(self, code: str, filename: str = "app/src/main/kotlin/com/mar/miwidget/Sample.kt") -> bool:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            f = root / filename
            f.parent.mkdir(parents=True)
            f.write_text(code, encoding="utf-8")
            ok, _, _ = check_source_dependencies(root)
            return ok

    def test_catches_non_ascii_forbidden_path_and_symlink_binary_suffixes(self) -> None:
        token = "grpo-" + "a" * 20
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._init_git_repo(root)

            # 1) Nested non-ASCII local.properties
            sub = root / "资料"
            sub.mkdir()
            (sub / "local.properties").write_text("sdk.dir=/tmp\n", encoding="utf-8")
            subprocess.run(["git", "add", "资料/local.properties"], cwd=root, check=True)
            ok, msgs = check_secrets_and_hygiene(root)
            self.assertFalse(ok)
            self.assertTrue(any("local.properties" in m for m in msgs))

            subprocess.run(["git", "rm", "-q", "-rf", "--cached", "资料"], cwd=root, check=True)
            (sub / "local.properties").unlink()

            # 2) Untracked worktree symlink with .png suffix pointing to token
            untracked_png = root / "untracked.png"
            os.symlink("target-" + token, untracked_png)
            ok_wt, msgs_wt = check_secrets_and_hygiene(root)
            self.assertFalse(ok_wt)
            self.assertTrue(any("symlink:untracked.png" in m for m in msgs_wt))
            untracked_png.unlink()

            # 3) Staged 120000 symlink with .png suffix, then worktree deleted
            staged_png = root / "review.png"
            os.symlink("staged-" + token, staged_png)
            subprocess.run(["git", "add", "review.png"], cwd=root, check=True)
            staged_png.unlink()
            ok_st, msgs_st = check_secrets_and_hygiene(root)
            self.assertFalse(ok_st)
            self.assertTrue(any("staged-symlink:review.png" in m for m in msgs_st))

            # 4) Committed 120000 symlink overwritten by clean regular worktree file
            staged_png.unlink(missing_ok=True)
            os.symlink("committed-" + token, staged_png)
            subprocess.run(["git", "add", "review.png"], cwd=root, check=True)
            subprocess.run(["git", "commit", "-q", "-m", "sym"], cwd=root, check=True)
            staged_png.unlink()
            staged_png.write_bytes(b"\x89PNG\r\n\x1a\n")
            ok_idx, msgs_idx = check_secrets_and_hygiene(root)
            self.assertFalse(ok_idx)
            self.assertTrue(any("index-symlink:review.png" in m for m in msgs_idx))

    def test_properties_load_semantics_escapes_continuations_and_placeholders(self) -> None:
        salt_key = "miwidget.chelaileSalt"
        token = "grpo-" + "b" * 20

        # Malicious equivalents under java.util.Properties.load must all fail:
        bad_samples = [
            f"{salt_key}:dummy_secret",
            f"  {salt_key}   dummy_secret",
            f"miwidget.chelaile\\u0053alt=dummy_secret",
            f"miwidget\\.chelaile\\Salt=dummy_secret",
            f"{salt_key}\fdummy_secret",
            f"{salt_key}=\\\\\\\n    dummy_secret",  # 3 backslashes -> continues onto next line!
            f"{salt_key}=first_secret\n{salt_key}=<placeholder>",  # duplicate key where 1st leaks
            f"{salt_key}=<{token}>",  # secret wrapped in <...>
            f"\\\n# comment \\\n{salt_key}=real_after_empty_cont",  # OpenJDK skips comment after empty continuation
            f"  \\\n  ! bang comment \\\n{salt_key}=real_after_bang",
        ]
        for sample in bad_samples:
            violations = scan_secret_text("sample.properties", sample, check_properties=True)
            self.assertTrue(violations, f"Expected failure for {sample!r}")

        # Valid multiline placeholder continuation must pass cleanly (0 violations)
        good_multiline = f"{salt_key}=\\\n  <review-placeholder>\n"
        self.assertEqual([], scan_secret_text("example.properties", good_multiline, check_properties=True))
        # Empty continuation followed by comment and placeholder-only line passes
        good_empty_cont_placeholder = f"\\\n# comment \\\n{salt_key}=<review-placeholder>\n"
        self.assertEqual([], scan_secret_text("example.properties", good_empty_cont_placeholder, check_properties=True))

        # Single trailing backslash at EOF & continuation edge cases matching OpenJDK LineReader
        for raw_in, expected in (
            ("\\", [(1, "", "")]),
            ("  \\", [(1, "", "")]),
            ("\\\n", [(1, "", "")]),
            ("\\\r", [(1, "", "")]),
            ("\\\r\n", []),
            ("\\\n ", []),
            ("\\\n  ", []),
            ("\\\n\n", []),
            ("  \\\n\n", []),
            ("\\\n\\\n", [(2, "", "")]),
            ("a\\\n ", [(1, "a", "")]),
        ):
            entries, errors = _parse_properties(raw_in)
            self.assertEqual([], errors, f"Unexpected errors for {raw_in!r}")
            self.assertEqual(expected, entries, f"Mismatch for {raw_in!r}")

    def test_kotlin_and_java_lexer_edge_cases(self) -> None:
        # Kotlin violations that must be caught:
        kt_bad = [
            'package com.mar.miwidget.data\nval x = com.mar.miwidget.work . Experience\n',
            'package com.mar.miwidget.data\nval x = "v=${com.mar.miwidget.work.Experience.configLock}"\n',
            'package com.mar.miwidget.config.sub\nval x = com . mar . miwidget . ui . MainActivity::class\n',
            'package com.mar.miwidget.data.review\nval s = """abc"""" + com.mar.miwidget.work.Experience.toString()\n',
            'package com.mar.miwidget.data.review\nval s = $$"${" + com.mar.miwidget.work.Experience.toString()\n',
            'package com.mar.miwidget.data.review\nval s = $$"""${safe} $${com.mar.miwidget.work.Experience}"""\n',
            'package com.mar.miwidget.data.review\nval s = "${\'\\u0027\'}" + com.mar.miwidget.work.Experience.toString()\n',
        ]
        for code in kt_bad:
            self.assertFalse(self._check_app_kt(code), f"Expected Kotlin layer violation for:\n{code}")

        # Kotlin safe string/escaped cases that must pass:
        self.assertTrue(
            self._check_app_kt('package com.mar.miwidget.data\nval s = $$"${com.mar.miwidget.work.Experience}"\n')
        )

        # Java violations that must be caught (including JLS §3.3 CR comment end, double \u005c, ignorable chars):
        java_bad = [
            'package com.mar.miwidget.data;\nclass A { Object x = "${" + com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n/* /* */ class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\nclass A { String s = """\n\\"""\n"""; Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\nclass A { Object x = com.mar.miwidget.\\u0077ork.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n// comment \\u000d class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\nclass A { String s = "\\u005c\\u005c"; Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\nclass A { Object x = com.mar.miwidget.w\\u200Bork.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n// \\u005c\\\\u000d class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n// \\u005c\\u000d class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n// \\u\u0660\u0660\u0660d class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
            'package com.mar.miwidget.data;\n// \\u\uff10\uff10\uff10\uff44 class A { Object x = com.mar.miwidget.work.Experience.INSTANCE; }\n',
        ]
        for code in java_bad:
            self.assertFalse(
                self._check_app_kt(code, "app/src/main/java/com/mar/miwidget/data/A.java"),
                f"Expected Java layer violation for:\n{code}",
            )

        # Java literal "${com.mar.miwidget.work.Experience}" is NOT interpolated in Java -> must pass!
        # Non-BMP mathematical bold digit \uD835\uDFD8 is rejected as a Java UTF-16 char hex escape -> comment stays closed.
        for java_ok in (
            'package com.mar.miwidget.data;\nclass A { String s = "${com.mar.miwidget.work.Experience}"; }\n',
            'package com.mar.miwidget.data;\n// \\u\U0001d7d8\U0001d7d8\U0001d7d8d com.mar.miwidget.work.Experience.INSTANCE\n',
        ):
            self.assertTrue(
                self._check_app_kt(java_ok, "app/src/main/java/com/mar/miwidget/data/Safe.java"),
                f"Unexpected violation for Java literal/comment:\n{java_ok}",
            )

        # :core wildcards and com.android.* / android.*
        for core_code in (
            'package com.mar.miwidget\nimport android.*\n',
            'package com.mar.miwidget\nval x = com.android.foo.Bar\n',
            'package com.mar.miwidget\nval x = android . os . Build.SDK_INT\n',
        ):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                f = root / "core/src/main/kotlin/com/mar/miwidget/Bad.kt"
                f.parent.mkdir(parents=True)
                f.write_text(core_code, encoding="utf-8")
                ok, _, _ = check_source_dependencies(root)
                self.assertFalse(ok, f"Expected :core violation for:\n{core_code}")

    def test_junit_requires_attributes_and_matching_testcase_counts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            xml = d / "TEST-Sample.xml"
            xml.write_text('<testsuite tests="1" failures="0" errors="0"><testcase name="a"><skipped/></testcase></testsuite>', encoding="utf-8")
            ok, msg = verify_junit_dir(d, ":sample")
            self.assertFalse(ok)
            self.assertIn("skipped", msg)

            xml.write_text('<testsuite tests="1" failures="0" errors="0" skipped="0"><testcase name="a"><skipped/></testcase></testsuite>', encoding="utf-8")
            ok2, _ = verify_junit_dir(d, ":sample")
            self.assertFalse(ok2)

    def test_sarif_disambiguates_by_subject(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sarif = root / "report.sarif"
            base = root / "baseline.json"
            base.write_text(json.dumps({
                "versionCheckRules": ["GradleDependency", "NewerVersionAvailable"],
                "entries": [{
                    "ruleId": "GradleDependency",
                    "level": "warning",
                    "uri": "gradle/libs.versions.toml",
                    "snippet": '"1.1.1"',
                    "subject": "androidx.glance:glance-appwidget",
                    "count": 1,
                }],
            }), encoding="utf-8")
            sarif.write_text(json.dumps({
                "runs": [{
                    "originalUriBaseIds": {"%SRCROOT%": {"uri": root.as_uri() + "/"}},
                    "results": [{
                        "ruleId": "GradleDependency",
                        "level": "warning",
                        "message": {"text": "A newer version of androidx.glance:glance-material than 1.1.1 is available: 1.2.0"},
                        "locations": [{"physicalLocation": {
                            "artifactLocation": {"uri": "gradle/libs.versions.toml", "uriBaseId": "%SRCROOT%"},
                            "region": {"snippet": {"text": '"1.1.1"'}},
                        }}],
                    }],
                }],
            }), encoding="utf-8")
            ok, _ = verify_sarif_baseline(root, sarif, base)
            self.assertFalse(ok)

            # Version check rule flapping between GradleDependency <-> NewerVersionAvailable for same subject must pass
            sarif.write_text(json.dumps({
                "runs": [{
                    "originalUriBaseIds": {"%SRCROOT%": {"uri": root.as_uri() + "/"}},
                    "results": [{
                        "ruleId": "NewerVersionAvailable",
                        "level": "warning",
                        "message": {"text": "A newer version of androidx.glance:glance-appwidget than 1.1.1 is available: 1.2.0"},
                        "locations": [{"physicalLocation": {
                            "artifactLocation": {"uri": "gradle/libs.versions.toml", "uriBaseId": "%SRCROOT%"},
                            "region": {"snippet": {"text": '"1.1.1"'}},
                        }}],
                    }],
                }],
            }), encoding="utf-8")
            ok_flap, _ = verify_sarif_baseline(root, sarif, base)
            self.assertTrue(ok_flap)

    def test_deps_cmd_fails_on_package_cycle(self) -> None:
        from contextlib import redirect_stderr, redirect_stdout
        from io import StringIO
        from check_lib import main as check_main
        for a_src, b_src in (
            (
                "package com.mar.miwidget.a\nimport com.mar.miwidget.b.B\nclass A\n",
                "package com.mar.miwidget.b\nimport com.mar.miwidget.a.A\nclass B\n",
            ),
            (
                "package com.mar.miwidget.a\nimport com.mar.miwidget.b.bar\nfun foo() = bar()\n",
                "package com.mar.miwidget.b\nimport com.mar.miwidget.a.foo\nfun bar() = foo()\n",
            ),
        ):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                a = root / "app/src/main/kotlin/com/mar/miwidget/a/A.kt"
                b = root / "app/src/main/kotlin/com/mar/miwidget/b/B.kt"
                a.parent.mkdir(parents=True)
                b.parent.mkdir(parents=True)
                a.write_text(a_src, encoding="utf-8")
                b.write_text(b_src, encoding="utf-8")
                ok, violations, cycles = check_source_dependencies(root)
                self.assertTrue(ok)
                self.assertEqual(["a -> b -> a"], cycles)
                out, err = StringIO(), StringIO()
                with redirect_stdout(out), redirect_stderr(err):
                    rc = check_main(["check_lib.py", "deps"], root=root)
                self.assertEqual(1, rc)
                self.assertIn("a -> b -> a", err.getvalue())

        # Case 3: 顶层函数与子包同名时（ui.fun dialog vs ui.dialog subpkg），work -> ui.dialog() <-> work 必须检出 ui -> work -> ui
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ui = root / "app/src/main/kotlin/com/mar/miwidget/ui/Ui.kt"
            ui_dlg = root / "app/src/main/kotlin/com/mar/miwidget/ui/dialog/Detail.kt"
            work = root / "app/src/main/kotlin/com/mar/miwidget/work/Work.kt"
            ui.parent.mkdir(parents=True)
            ui_dlg.parent.mkdir(parents=True)
            work.parent.mkdir(parents=True)
            ui.write_text("package com.mar.miwidget.ui\nimport com.mar.miwidget.work.Work\nfun dialog() = Work()\n", encoding="utf-8")
            ui_dlg.write_text("package com.mar.miwidget.ui.dialog\nclass Detail\n", encoding="utf-8")
            work.write_text("package com.mar.miwidget.work\nimport com.mar.miwidget.ui.dialog\nclass Work { val x = dialog() }\n", encoding="utf-8")
            out, err = StringIO(), StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                rc = check_main(["check_lib.py", "deps"], root=root)
            self.assertEqual(1, rc)
            self.assertIn("ui -> work -> ui", err.getvalue())

        # Case 4: :app 根包 -> :app config -> :core client（合法单向跨模块依赖）绝不可误判回退为根包环
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app_root = root / "app/src/main/kotlin/com/mar/miwidget/App.kt"
            cfg = root / "app/src/main/kotlin/com/mar/miwidget/config/Options.kt"
            core = root / "core/src/main/kotlin/com/mar/miwidget/client/Parser.kt"
            app_root.parent.mkdir(parents=True)
            cfg.parent.mkdir(parents=True)
            core.parent.mkdir(parents=True)
            app_root.write_text("package com.mar.miwidget\nimport com.mar.miwidget.config.Options\nclass App\n", encoding="utf-8")
            cfg.write_text("package com.mar.miwidget.config\nimport com.mar.miwidget.client.Parser\nclass Options\n", encoding="utf-8")
            core.write_text("package com.mar.miwidget.client\nclass Parser\n", encoding="utf-8")
            out, err = StringIO(), StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                rc = check_main(["check_lib.py", "deps"], root=root)
            self.assertEqual(0, rc, msg=err.getvalue())

        # Case 5: 根包顶层属性链（com.mar.miwidget.api.toString()）形成跨包环，必须检出并返回 1
        # Case 5b: 同名 `:core` 测试包（core/src/test/.../api）不得干扰 `:app` 依赖判定
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app_root = root / "app/src/main/kotlin/com/mar/miwidget/App.kt"
            cfg = root / "app/src/main/kotlin/com/mar/miwidget/config/Options.kt"
            core_test = root / "core/src/test/kotlin/com/mar/miwidget/api/ParserTest.kt"
            app_root.parent.mkdir(parents=True)
            cfg.parent.mkdir(parents=True)
            core_test.parent.mkdir(parents=True)
            app_root.write_text("package com.mar.miwidget\nimport com.mar.miwidget.config.Options\nval api = Options()\n", encoding="utf-8")
            cfg.write_text("package com.mar.miwidget.config\nclass Options\nfun label() = com.mar.miwidget.api.toString()\n", encoding="utf-8")
            core_test.write_text("package com.mar.miwidget.api\nclass ParserTest\n", encoding="utf-8")
            out, err = StringIO(), StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                rc = check_main(["check_lib.py", "deps"], root=root)
            self.assertEqual(1, rc)
            self.assertIn("com.mar.miwidget -> config -> com.mar.miwidget", err.getvalue())

        # Case 6: config 不得依赖 data / work / ui（与 ARCHITECTURE.md 强制约束一致）
        for forbidden in ("data.Row", "work.Runner", "ui.Screen"):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                cfg = root / "app/src/main/kotlin/com/mar/miwidget/config/Options.kt"
                cfg.parent.mkdir(parents=True)
                cfg.write_text(f"package com.mar.miwidget.config\nimport com.mar.miwidget.{forbidden}\nclass Options\n", encoding="utf-8")
                out, err = StringIO(), StringIO()
                with redirect_stdout(out), redirect_stderr(err):
                    rc = check_main(["check_lib.py", "deps"], root=root)
                self.assertEqual(1, rc, msg=f"expected layer violation for config -> {forbidden}")


if __name__ == "__main__":
    unittest.main()
