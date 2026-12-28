"""Compare the packaged SDK process with a direct Java call to Fiji's actual plugin."""
import hashlib
import json
import os
import sys
from pathlib import Path
import struct
import subprocess as sp
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
JAR = Path(sys.argv[1]).resolve() / 'bridge.jar'
installed = JAR.parents[1].name == 'leeuwen.imagej-bridge'
store = JAR.parents[3] if installed else JAR.parent
suffix = 'leeuwen.imagej-bridge' if installed else ''
DATA = store/'plugin-data'/suffix
if not DATA.exists():
    DATA = store/'provider-data'/suffix
EXT = DATA / 'extensions/fiji.auto_threshold/1.18.0'
PLUGIN = EXT / 'Auto_Threshold-1.18.0.jar'
RUNTIME = EXT / 'ij-1.54p.jar'
JAVA = ['java', '-Djava.awt.headless=true']


def request(op, payload, rid='r'):
    return (json.dumps(dict(protocol_version='1.0.0', request_id=rid, op=op, payload=payload))+'\n').encode()


def call(proc, op, payload):
    proc.stdin.write(request(op, payload))
    proc.stdin.flush()
    reply = json.loads(proc.stdout.readline())
    assert reply['request_id'] == 'r' and reply['type'] == 'response', reply
    return reply


def verify(tmp):
    with zipfile.ZipFile(JAR) as jar:
        assert not any(name.startswith(('fiji/', 'ij/')) for name in jar.namelist())
    cp = os.pathsep.join(map(str, [PLUGIN, RUNTIME, tmp]))
    sp.run(['javac', '-cp', cp, '-d', tmp, ROOT/'tests/FijiReference.java'], check=True, timeout=20)
    cmd = [JAR.parent/'bridge']
    # Bridge itself remains available even with missing or corrupted extension files.
    isolated = tmp / 'empty bridge'
    test_ext = isolated / 'plugin-data' / EXT.relative_to(DATA)
    test_ext.mkdir(parents=True)
    (isolated/'manifest.json').write_bytes((JAR.parent/'manifest.json').read_bytes())
    (isolated / 'bridge.jar').write_bytes(JAR.read_bytes())
    (isolated / 'lib').symlink_to(JAR.parent/'lib', target_is_directory=True)
    (test_ext / RUNTIME.name).write_bytes(RUNTIME.read_bytes())
    for broken in (False, True):
        if broken:
            (test_ext / PLUGIN.name).write_bytes(bytes(PLUGIN.stat().st_size))
        check = sp.run(JAVA + ['-jar', isolated / 'bridge.jar'],
                       input=request('handshake', {}) + request('list', {}) + request('run', {'command_id':'fiji.auto_threshold'}),
                       capture_output=True, check=True, timeout=10)
        hs, listing, run = map(json.loads, check.stdout.splitlines())
        assert hs['ok'] and listing['payload']==[] and run['error']['code']=='unsupported'
    print('Missing/altered extension rejected, empty Bridge works, no embedded ij or fiji classes')
    with sp.Popen(cmd, stdin=sp.PIPE, stdout=sp.PIPE) as proc:
        try:
            assert call(proc, 'handshake', {})['payload']['package_id']=='leeuwen.imagej-bridge'
            specs = call(proc, 'list', {})['payload']
            assert {v['id'] for v in specs} == {'fiji.auto_threshold','ij.math','ij.flip','ij.shadows'}
            for spec in specs:
                assert call(proc, 'describe', {'command_id':spec['id']})['payload']==spec
                for bpp in (1, 2):
                    for method in spec['params'][0]['kind']['options']:
                        w, h = 20, 12
                        data = b''.join(struct.pack('<B' if bpp==1 else '<H', (i*i+7*i+19)%233 + (33000 if bpp==2 else 0)) for i in range(w*h))
                        for roi in [None, [2, 3, 15, 9]]:
                            task = Path(tempfile.mkdtemp(dir=tmp))
                            (task/'input.raw').write_bytes(data)
                            meta = dict(width=w,height=h,format='gray'+str(bpp*8),color=False,has_alpha=False,microns_per_px=0.107)
                            art = dict(role='input',kind='raw_frame',path='input.raw',byte_len=len(data),frame=meta,sha256=hashlib.sha256(data).hexdigest())
                            run = dict(command_id=spec['id'],task_dir=str(task),task_id='t',artifacts=[art],budget_bytes=len(data),roi=roi,params=dict(method=method),preview=bool(roi))
                            response = call(proc,'run',run)
                            assert response['ok'], response
                            result = response['payload']
                            x,y,x1,y1 = roi or [0,0,w,h]
                            spans = [(row*w+x)*bpp for row in range(y,y1)]
                            stride = (x1-x)*bpp
                            (tmp/'crop').write_bytes(b''.join(data[i:i+stride] for i in spans))
                            direct = sp.check_output(JAVA+['-cp',cp,'FijiReference',str(x1-x),str(y1-y),tmp/'crop',method,tmp/'reference',spec['id']],timeout=10)
                            expected = bytearray(data)
                            crop = (tmp/'reference').read_bytes()
                            for row,offset in enumerate(spans):
                                expected[offset:offset+stride] = crop[row*stride:(row+1)*stride]
                            output = result['artifacts'][0]
                            assert output['frame']==meta and output['sha256']==hashlib.sha256(expected).hexdigest()
                            if spec['id']=='fiji.auto_threshold':
                                assert result['metadata']['threshold']==int(direct)
                            else:
                                assert 'threshold' not in result['metadata']
                            assert (task/output['path']).read_bytes()==expected and (task/'input.raw').read_bytes()==data
                        print(spec['id'],meta['format'], method, 'full + ROI: byte-identical to reference')
            for override, code in [({'params':{'method':'macro'}},'invalid_input'), ({'roi':[0,1,99,2]},'invalid_input'), ({'budget_bytes':1},'budget_exceeded'),
                                   ({'artifacts':[dict(art,path='../input.raw')]},'security_violation'),
                                   ({'artifacts':[dict(art,sha256='0'*64)]},'security_violation')]:
                assert call(proc,'run',dict(run,**override))['error']['code']==code
            print('Invalid ROI, budget, path and hash rejected')
        finally:
            proc.stdin.close()
            proc.wait(timeout=10)

if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as folder:
        verify(Path(folder))
