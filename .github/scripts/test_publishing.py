"""Release guards must reject mismatched tags, coordinates and incomplete uploads."""

import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch


def load(name):
    path = Path(__file__).with_name(name + '.py')
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


pathref = load('mill_pathref')
release = load('validate-release')
verify = load('verify-published')


class ReleaseGuardTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.versions = {f'{module}.publishVersion': '1.2.3' for module in release.ARTIFACTS}
        self.poms = {}
        self.paths = []
        dependency = next(iter(release.ARTIFACTS.values()))
        for module, artifact in release.ARTIFACTS.items():
            path = Path(self.folder.name) / f'{artifact}.pom'
            path.write_text(f'''<project xmlns="http://maven.apache.org/POM/4.0.0">
<groupId>com.worxbend</groupId><artifactId>{artifact}</artifactId><version>1.2.3</version>
<dependencies><dependency><groupId>com.worxbend</groupId><artifactId>{dependency}</artifactId>
<version>1.2.3</version></dependency></dependencies></project>''')
            self.paths.append(path)
            self.poms[f'{module}.pom'] = f'ref:v0:075ba446:dc65ce14:{path}'
        self.environment = {'GITHUB_REF_TYPE': 'tag', 'GITHUB_REF_NAME': 'v1.2.3',
                            'GITHUB_SHA': 'commit', 'VALIDATED_SHA': 'commit'}
        self.tagged_commit = 'commit'
        self.env = patch.dict(os.environ, self.environment)
        self.env.start()
        self.addCleanup(self.env.stop)

    def output(self, *args):
        if args[0] == 'git':
            return 'commit' if args[-1] == 'HEAD' else self.tagged_commit
        return json.dumps(self.versions if args[-1].endswith('.publishVersion') else self.poms)

    def run_guard(self):
        with patch.object(release, 'output', side_effect=self.output):
            release.main()

    def test_matching_release(self):
        self.run_guard()

    def test_branch_and_snapshot_rejected(self):
        for changes in ({'GITHUB_REF_TYPE': 'branch'}, {'GITHUB_REF_NAME': 'v1.2.3-SNAPSHOT'},
                        {'GITHUB_REF_NAME': 'v1.2.3;echo'}):
            with self.subTest(changes=changes), patch.dict(os.environ, changes):
                with self.assertRaises(ValueError):
                    self.run_guard()

    def test_validated_and_tag_commits_must_match(self):
        with patch.dict(os.environ, {'VALIDATED_SHA': 'other'}):
            with self.assertRaises(ValueError):
                self.run_guard()
        self.tagged_commit = 'other'
        with self.assertRaises(ValueError):
            self.run_guard()

    def test_one_wrong_module_version_rejected(self):
        self.versions[next(iter(self.versions))] = '9.9.9'
        with self.assertRaises(ValueError):
            self.run_guard()

    def test_wrong_group_and_internal_dependency_rejected(self):
        original = self.paths[0].read_text()
        for xml in (original.replace('com.worxbend', 'io.worxbend', 1),
                    original.replace('<version>1.2.3</version></dependency>',
                                     '<version>0.0.1</version></dependency>')):
            with self.subTest(xml=xml):
                self.paths[0].write_text(xml)
                with self.assertRaises(ValueError):
                    self.run_guard()

    def test_portable_mill_out_pom_refs_accepted(self):
        root = Path(self.folder.name)
        out_dir = root / 'out'
        out_dir.mkdir()
        portable_poms = {}
        for (module, artifact), existing in zip(release.ARTIFACTS.items(), self.paths):
            dest = out_dir / f'{artifact}.pom'
            dest.write_text(existing.read_text())
            portable_poms[f'{module}.pom'] = f'ref:v0:075ba446:dc65ce14:$MILL_OUT/{artifact}.pom'
        self.poms = portable_poms
        with patch.object(release, 'ROOT', root), patch.dict(os.environ, {'MILL_OUTPUT_DIR': ''}):
            self.run_guard()

    def test_malformed_pom_pathref_rejected(self):
        first_key = next(iter(self.poms))
        self.poms[first_key] = f'ref:v0:nothex:{self.paths[0]}'
        with self.assertRaises(ValueError):
            self.run_guard()


class PublishedArtifactsTest(unittest.TestCase):
    def test_requires_all_four_files_and_exact_coordinates(self):
        artifact = next(iter(verify.ARTIFACTS.values()))
        data = {'meta': {'group': 'com.worxbend', 'id': artifact, 'version': '1.2.3'},
                'payload': [[f'ref:v0:075ba446:/tmp/{suffix}', f'{artifact}-1.2.3{suffix}']
                            for suffix in ('.pom', '.jar', '-sources.jar', '-javadoc.jar')]}
        self.assertEqual(len(verify.artifact_files(data, artifact, '1.2.3')), 4)
        with self.assertRaises(ValueError):
            verify.artifact_files(data, artifact, '9.9.9')
        data['payload'].pop()
        with self.assertRaises(ValueError):
            verify.artifact_files(data, artifact, '1.2.3')

    def test_resolves_mill_1_4_portable_payload_refs(self):
        artifact = next(iter(verify.ARTIFACTS.values()))
        root = Path('/workspace/codeberg4s')
        data = {
            'meta': {'group': 'com.worxbend', 'id': artifact, 'version': '1.2.3'},
            'payload': [
                ['ref:v0:075ba446:dc65ce14:$MILL_OUT/modules/domain/pom.dest/a.pom', f'{artifact}-1.2.3.pom'],
                ['ref:v0:7d56664c:6767057d:$MILL_OUT/modules/domain/jar.dest/out.jar', f'{artifact}-1.2.3.jar'],
                ['qref:v1:d77620db::$WORKSPACE/custom/sources.jar', f'{artifact}-1.2.3-sources.jar'],
                ['ref:v0:274470c8:/abs/path/javadoc.jar', f'{artifact}-1.2.3-javadoc.jar'],
            ],
        }
        with patch.object(verify, 'ROOT', root), patch.dict(os.environ, {'MILL_OUTPUT_DIR': ''}):
            resolved = verify.artifact_files(data, artifact, '1.2.3')
        self.assertEqual(
            [local for local, _ in resolved],
            [
                root / 'out/modules/domain/pom.dest/a.pom',
                root / 'out/modules/domain/jar.dest/out.jar',
                root / 'custom/sources.jar',
                Path('/abs/path/javadoc.jar'),
            ],
        )

    def test_credentials_restricted_to_own_github_repository(self):
        self.assertEqual(verify.request_headers(verify.CENTRAL), {})
        with self.assertRaises(ValueError):
            verify.request_headers('https://example.com/maven')
        with self.assertRaises(ValueError):
            verify.request_headers('https://maven.pkg.github.com/someone/else')


class PathRefTest(unittest.TestCase):
    def setUp(self):
        self.root = Path('/workspace/codeberg4s')

    def test_mill_1_4_five_field_portable_refs(self):
        with patch.dict(os.environ, {'MILL_OUTPUT_DIR': '', 'COURSIER_CACHE': '/cache/cs'}):
            self.assertEqual(
                pathref.resolve_pathref(
                    'ref:v0:075ba446:dc65ce14:$MILL_OUT/modules/domain/pom.dest/domain.pom',
                    self.root,
                ),
                self.root / 'out/modules/domain/pom.dest/domain.pom',
            )
            self.assertEqual(
                pathref.resolve_pathref('qref:v1:8800334a::$WORKSPACE/modules/domain/src/A.scala', self.root),
                self.root / 'modules/domain/src/A.scala',
            )
            self.assertEqual(
                pathref.resolve_pathref(
                    'qref:v1:8800334a::$COURSIER/https/repo1.maven.org/maven2/dep.jar',
                    self.root,
                ),
                Path('/cache/cs/https/repo1.maven.org/maven2/dep.jar'),
            )

    def test_mill_output_dir_overrides(self):
        with patch.dict(os.environ, {'MILL_OUTPUT_DIR': '/tmp/custom-out'}):
            self.assertEqual(
                pathref.resolve_pathref('ref:v0:075ba446:dc65ce14:$MILL_OUT/a/b.jar', self.root),
                Path('/tmp/custom-out/a/b.jar'),
            )
        with patch.dict(os.environ, {'MILL_OUTPUT_DIR': 'custom-rel-out'}):
            self.assertEqual(
                pathref.resolve_pathref('ref:v0:075ba446:dc65ce14:$MILL_OUT/a/b.jar', self.root),
                self.root / 'custom-rel-out/a/b.jar',
            )

    def test_coursier_platform_defaults(self):
        with patch.dict(os.environ, {'COURSIER_CACHE': '', 'XDG_CACHE_HOME': '/xdg/cache'}), \
                patch.object(sys, 'platform', 'linux'):
            self.assertEqual(
                pathref.resolve_pathref('qref:v1:8800334a::$COURSIER/v/dep.jar', self.root),
                Path('/xdg/cache/coursier/v1/v/dep.jar'),
            )
        with patch.dict(os.environ, {'COURSIER_CACHE': '', 'XDG_CACHE_HOME': ''}), \
                patch.object(sys, 'platform', 'darwin'):
            self.assertEqual(
                pathref.resolve_pathref('qref:v1:8800334a::$COURSIER/v/dep.jar', self.root),
                Path.home() / 'Library/Caches/Coursier/v1/v/dep.jar',
            )

    def test_legacy_four_field_refs(self):
        self.assertEqual(
            pathref.resolve_pathref('ref:v0:3cca3705:/home/user/project/out/a.pom', self.root),
            Path('/home/user/project/out/a.pom'),
        )
        self.assertEqual(
            pathref.resolve_pathref('qref:v1:ABCD1234:/opt/jars/lib.jar', self.root),
            Path('/opt/jars/lib.jar'),
        )

    def test_malformed_refs_rejected(self):
        bad_refs = [
            '',
            '/tmp/plain.pom',
            'ref:v0:hash:/tmp/nonhex.pom',
            'ref:v0:deadbeef:',
            'ref:v0:deadbeef:cafebabe:',
            'ref:v0:deadbeef:cafebabe:12345678:/tmp/six-fields.pom',
            'ref:v0:deadbeef:relative/path.pom',
            'ref:v0:deadbeef:cafebabe:$UNKNOWN/path.pom',
            'ref:v0:deadbeef:cafebabe:$MILL_OUT/',
            'ref:v0:deadbeef:cafebabe:$WORKSPACE//etc/passwd',
            'xref:v0:deadbeef:/tmp/bad-tag.pom',
        ]
        for bad in bad_refs:
            with self.subTest(ref=bad):
                with self.assertRaises(ValueError):
                    pathref.resolve_pathref(bad, self.root)


if __name__ == '__main__':
    unittest.main()
