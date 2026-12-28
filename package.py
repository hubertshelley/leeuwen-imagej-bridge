"""Build the Bridge's private Java image and backend, without Maven or a system JRE."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from urllib.request import urlopen

EXE = '.exe' if os.name == 'nt' else ''
TARGET = Path('target').resolve()
TOOLS = Path(os.environ.get('BRIDGE_TOOLS_DIR', TARGET / 'ij-tools')).resolve()
RES = Path('src/main/resources')
# Include the modules used by the dynamically loaded filters and HTTPS, not just bridge.jar.
MODULES = 'java.desktop,java.net.http,java.sql,java.compiler,java.rmi,java.scripting,jdk.crypto.ec,jdk.unsupported'


def jdk_bin():
    candidates = []
    if os.getenv('JAVA_HOME'):
        candidates.append(Path(os.environ['JAVA_HOME']) / 'bin')
    candidates.extend([TOOLS / 'jdk/Contents/Home/bin', TOOLS / 'jdk/bin'])
    if shutil.which('jlink'):
        candidates.append(Path(shutil.which('jlink')).resolve().parent)
    if sys.platform == 'darwin' and Path('/usr/libexec/java_home').exists():
        home = subprocess.run(['/usr/libexec/java_home', '-v', '17+'], capture_output=True, text=True)
        if home.returncode == 0:
            candidates.append(Path(home.stdout.strip()) / 'bin')
    for path in candidates:
        if not all(os.access(path / (tool + EXE), os.X_OK) for tool in ('javac', 'jar', 'jlink')):
            continue
        version = subprocess.run([path / ('jlink' + EXE), '--version'], capture_output=True, text=True)
        major = version.stdout.split('.')[0].strip()
        if version.returncode == 0 and major.isdigit() and int(major) >= 17:
            return path.resolve()
    sys.exit('Bridge 源码打包需要完整 JDK 17+（含 jlink），请设置 JAVA_HOME 或在 BRIDGE_TOOLS_DIR/jdk 提供。安装成品无需 JDK。')


def dependency(relative, digest, dest):
    for repo in (TOOLS / 'm2', Path.home() / '.m2/repository', TARGET / 'deps'):
        cached = repo / relative
        if cached.is_file():
            break
    else:
        if os.getenv('CARGO_NET_OFFLINE') == 'true':
            sys.exit(f'Bridge 离线构建缺少 {relative}，请先缓存依赖。')
        cached.parent.mkdir(parents=True, exist_ok=True)
        with urlopen('https://repo.maven.apache.org/maven2/' + relative, timeout=30) as response:
            data = response.read(4 * 1024 * 1024)
        if hashlib.sha256(data).hexdigest() != digest:
            sys.exit(f'Bridge 依赖下载校验失败：{relative}')
        cached.write_bytes(data)
    jar = dest / cached.name
    shutil.copyfile(cached, jar)
    if hashlib.sha256(jar.read_bytes()).hexdigest() != digest:
        sys.exit(f'Bridge 依赖校验失败：{cached}')
    return jar


def build(profile, work):
    jdk = jdk_bin()
    bundle = work / 'plugin'
    lib = bundle / 'lib'
    lib.mkdir(parents=True)
    gson = dependency('com/google/code/gson/gson/2.13.2/gson-2.13.2.jar',
                      'dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0', lib)
    dependency('net/imagej/ij/1.54p/ij-1.54p.jar',
               '2e1a09961dfb41cee66ddc821b2577a41a072566ce45a49bae69267099741e20', lib)
    classes = work / 'classes'
    classes.mkdir()
    subprocess.run([jdk / ('javac' + EXE), '--release', '17', '-encoding', 'UTF-8', '-proc:none',
                    '-cp', gson, '-d', classes, *sorted(Path('src/main/java').rglob('*.java'))], check=True)
    for resource in RES.glob('*.json'):
        shutil.copy2(resource, classes)
    if EXE:
        # The SDK manifest embedded in the jar is also used when rebuilding the catalog.
        path = classes / 'manifest.json'
        data = json.loads(path.read_text(encoding='utf-8'))
        data['entrypoint'] = 'bridge.exe'
        path.write_text(json.dumps(data, ensure_ascii=False), encoding='utf-8')
    # ImageJ stays off the backend classpath: only the verified adapter loads it.
    manifest = work / 'MANIFEST.MF'
    manifest.write_text(f'Main-Class: bridge.Main\nClass-Path: lib/{gson.name}\n\n', encoding='ascii')
    subprocess.run([jdk / ('jar' + EXE), '--create', '--file', bundle / 'bridge.jar', '--manifest', manifest,
                    '-C', classes, '.'], check=True)
    image = work / 'image'
    subprocess.run([jdk / ('jlink' + EXE), '--add-modules', MODULES, '--no-header-files', '--no-man-pages',
                    '--strip-debug', '--output', image], check=True)
    # Materialize jlink's internal legal-file links: the SDK store copies regular files only.
    for link in image.rglob('*'):
        if link.is_symlink() and image not in link.resolve(strict=True).parents:
            sys.exit(f'Bridge 运行时包含外部链接：{link.name}')
    shutil.copytree(image, bundle / 'runtime')
    native = TARGET / 'native' / profile
    entry = 'bridge' + EXE
    for source in [classes / 'manifest.json', (native if EXE else RES) / entry,
                   *RES.glob('THIRD-PARTY*.txt'), native / ('bridge-manager' + EXE)]:
        shutil.copy2(source, bundle)
    (bundle / entry).chmod(0o755)
    result = subprocess.check_output([bundle / entry, 'discover', lib], timeout=30)
    if json.loads(result) != json.loads((RES / 'imagej-filters.json').read_text(encoding='utf-8')):
        sys.exit('Bridge 内置 ImageJ 试算结果与适配目录不一致。')
    out = TARGET / 'plugin'
    out.mkdir(exist_ok=True)
    # Replace build outputs only, never remove a standalone user's extension store.
    for artifact in bundle.iterdir():
        dest = out / artifact.name
        if dest.exists() and dest.is_dir():
            dest.rename(work / ('old-' + artifact.name))
        artifact.replace(dest)
    print(f'Bridge plugin: {out} (private Java + ImageJ)')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory(dir=TARGET) as tmp:
        build(sys.argv[1], Path(tmp))
