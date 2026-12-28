"""Offline management regression: no user store, network, or SDK host needed."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def verify(root, offline):
    package = root / 'installed/leeuwen.imagej-bridge/0.1.0'
    bundle = Path(__file__).resolve().parents[1] / 'target/plugin'
    key = 'fiji.auto_threshold'
    data = root / 'plugin-data/leeuwen.imagej-bridge/extensions' / key / '1.18.0'
    shutil.copytree(bundle, package)

    def run(*args, success=True):
        res = subprocess.run([package/'bridge', *args], timeout=15,
                             env=dict(os.environ, PATH='', JAVA_HOME='/missing', JAVA_TOOL_OPTIONS='-XX:Invalid'),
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
    items = json.loads(run('catalog'))
    assert [x['id'] for x in items] == [key, 'ij.flip', 'ij.math', 'ij.shadows']
    generated = json.loads(run('discover', offline))
    index = Path(__file__).resolve().parents[1]/'src/main/resources/imagej-filters.json'
    assert generated == json.loads(index.read_text()), 'offline index differs from runtime discovery'
    assert sum(len(f['args']) for f in generated)==14
    assert all(x['state']=='ABSENT' and x['official_site'].startswith('https://') for x in items)
    assert 'sites.imagej.net/Fiji/' in run('plan',key)
    assert 'Bridge 内置' in run('plan','ij.math')
    assert 'Bridge 内置' in run('plan', key)
    run('plan', 'unadapted', success=False)
    run('install', key, success=False)
    assert not (root/'plugin-data').exists()
    run('install', key, '--offline', offline, success=False)
    assert not data.exists()
    print('Official plans offline, no writes; invalid sources and missing confirmation rejected')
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
    # Simulate a fresh SDK installation; plugin data must not be a child of the SDK package.
    package.rename(root/'previous-plugin')
    shutil.copytree(bundle, package)
    check(False)
    assert data.is_dir()
    run('enable', key, '--confirm')
    check(True)
    run('remove', key, '--confirm')
    check(False)
    assert not data.exists() and (package/'bridge.jar').is_file()
    print('Plugin replacement retained data; extension removal retained empty Bridge')
    tree = root/'My Fiji.app'
    plugin = tree/'plugins'/items[0]['plugin']
    runtime = tree/'jars'/items[0]['runtime']
    plugin.parent.mkdir(parents=True)
    runtime.parent.mkdir()
    shutil.copy2(offline/plugin.name, plugin)
    assert 'Bridge 内置' in run('plan', key, '--offline', plugin)
    run('install', key, '--offline', plugin, '--confirm')
    check(True)
    run('remove', key, '--confirm')
    shutil.copy2(offline/runtime.name, runtime)
    other = plugin.parent/'unadapted.jar'
    other.write_bytes(b'not an adapter')
    run('plan', key, '--offline', other, success=False)
    for src in (plugin, runtime, tree):
        plan = run('plan', key, '--offline', src)
        assert str(plugin.resolve()) in plan and str(runtime.resolve()) in plan
    run('install', key, '--offline', plugin, '--confirm')
    check(True)
    run('install', 'ij.flip', '--offline', runtime, '--confirm')
    for adapter in items[2:]:
        run('install', adapter['id'], '--confirm')
    def enabled():
        return [s['id'] for s in json.loads(run('status'))['commands']]
    assert enabled() == [s['id'] for s in items]
    run('disable', 'ij.math', '--confirm')
    assert enabled()==[key,'ij.flip','ij.shadows']
    def restored():
        return [c['id'] for c in json.loads(run('restore-catalog', package))['commands']]
    assert restored() == enabled()
    # Existing stores are reused, not silently migrated or re-enabled.
    (root/'plugin-data').rename(root/'provider-data')
    assert restored() == enabled() == [key,'ij.flip','ij.shadows']
    (root/'provider-data').rename(root/'plugin-data')
    (data/runtime.name).write_bytes(b'corrupt')
    assert restored() == ['ij.flip','ij.shadows']
    assert json.loads(run('catalog'))[0]['state']=='INVALID'
    assert enabled()==['ij.flip','ij.shadows']
    run('enable', key, '--confirm', success=False)
    run('remove', key, '--confirm')
    assert enabled()==['ij.flip','ij.shadows'] and other.exists() and runtime.exists()
    print('Split Fiji import, independent state, rejection of unknown/damaged files verified')
    (package/'runtime').rename(package/'missing-runtime')
    run('catalog', success=False)
    print('Relocated plugin uses its own Java, standalone Fiji JAR and offline ImageJ verified')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp:
        verify(Path(tmp), Path(sys.argv[1]).resolve())
