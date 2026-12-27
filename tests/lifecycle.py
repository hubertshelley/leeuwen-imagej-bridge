"""Offline management regression: no user store, network, or SDK host needed."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def verify(root, offline):
    package = root / 'installed/leeuwen.imagej-bridge/0.1.0'
    bundle = Path(__file__).resolve().parents[1] / 'target/plugin'
    key = 'fiji.auto_threshold'
    data = root / 'provider-data/leeuwen.imagej-bridge/extensions' / key / '1.18.0'
    shutil.copytree(bundle, package)

    def run(*args, success=True):
        res = subprocess.run(['java', '-jar', package/'bridge.jar', *args], timeout=15,
                             capture_output=True, text=True)
        assert (res.returncode == 0) == success, (args, res.stdout, res.stderr)
        return res.stdout

    def check(enabled):
        catalog = json.loads((package/'manifest.json').read_text())
        live = json.loads(run('status'))
        assert catalog['id'] == live['id'] == 'leeuwen.imagej-bridge'
        assert catalog['commands'] == live['commands']
        assert [c['id'] for c in live['commands']] == ([key] if enabled else [])

    check(False)
    for url in ('http://example.org', 'https://x:y@example.org', 'https://example.org/?key=abc'):
        run('plan', key, '--site', url, success=False)
    run('install', key, '--confirm', success=False)
    run('install', key, '--offline', offline, success=False)
    assert not data.exists()
    print('No default source, invalid sources and missing confirmation rejected')
    assert 'GPL-3.0-or-later' in run('plan', key, '--offline', offline)
    run('install', key, '--offline', offline, '--confirm')
    check(True)
    assert len(list(data.glob('*.jar'))) == 2
    bad = root / 'bad'
    bad.mkdir()
    (bad/'Auto_Threshold-1.18.0.jar').write_bytes(b'corrupt')
    run('install', key, '--offline', bad, '--confirm', success=False)
    check(True)
    assert not list(data.parent.glob('.stage-*'))
    run('disable', key, '--confirm')
    check(False)
    assert data.is_dir()
    run('enable', key, '--confirm')
    check(True)
    print('Verified install, failed update preservation, disable, re-enable')
    # Simulate a fresh SDK installation; provider data must not be a child of the SDK package.
    package.rename(root/'previous-provider')
    shutil.copytree(bundle, package)
    check(False)
    assert data.is_dir()
    run('enable', key, '--confirm')
    check(True)
    run('remove', key, '--confirm')
    check(False)
    assert not data.exists() and (package/'bridge.jar').is_file()
    print('Provider replacement retained data; extension removal retained empty provider')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp:
        verify(Path(tmp), Path(sys.argv[1]).resolve())
