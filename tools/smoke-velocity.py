#!/usr/bin/env python3
"""Run an already obtained Velocity server and Meteor plugin in a disposable loopback-only directory."""
import argparse
import json
import re
import secrets
import shutil
import socket
import struct
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('server',type=Path)
parser.add_argument('plugin',type=Path)
parser.add_argument('--java',default='java')
parser.add_argument('--log',type=Path)
args=parser.parse_args()
server=args.server.resolve(strict=True)
plugin=args.plugin.resolve(strict=True)

def varint(value):
    value &= 0xffffffff
    result=bytearray()
    while value & ~0x7f:
        result.append((value & 0x7f)|0x80);value >>= 7
    result.append(value)
    return bytes(result)
def read_int(s):
    value=0
    for pos in range(5):
        b=s.read(1)
        if not b: raise EOFError('Missing VarInt')
        value |= (b[0]&127)<<(pos*7)
        if not (b[0]&128): return value
    raise ValueError('Invalid VarInt')
def packet(content):return varint(len(content))+content
def ping(port):
    host=b'localhost'
    with socket.create_connection(('127.0.0.1',port),3) as sock:
        sock.settimeout(3)
        sock.sendall(packet(varint(0)+varint(767)+varint(len(host))+host+struct.pack('>H',port)+varint(1))+packet(varint(0)))
        f=sock.makefile('rb')
        length=read_int(f)
        assert 0<length<=262144, f'Invalid packet size {length}'
        assert read_int(f)==0
        length=read_int(f)
        assert 0<length<=262144
        return json.loads(f.read(length))

with tempfile.TemporaryDirectory(prefix='meteor-velocity-smoke-') as directory:
    root=Path(directory)
    with socket.socket() as reserve:
        reserve.bind(('127.0.0.1',0))
        port=reserve.getsockname()[1]
    with zipfile.ZipFile(server) as z:
        config=z.read('default-velocity.toml').decode()
    config,n=re.subn(r'(?m)^bind\s*=.*$',f'bind = "127.0.0.1:{port}"',config)
    assert n==1,'Expected exactly one bind configuration'
    (root/'velocity.toml').write_text(config)
    (root/"forwarding.secret").write_text(secrets.token_urlsafe(32))
    (root/'plugins').mkdir()
    (root/"plugins/bStats").mkdir()
    (root/"plugins/bStats/config.txt").write_text("enabled: false\n")
    shutil.copy2(plugin,root/'plugins/universalmeteor.jar')
    logfile=root/'smoke.log'
    with logfile.open('wb') as log:
        proc=subprocess.Popen([args.java,'-Xms128m','-Xmx512m','-jar',str(server)],cwd=root,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT)
        try:
            limit=time.monotonic()+75
            while time.monotonic()<limit:
                output=logfile.read_text(errors='replace')
                if proc.poll() is not None: raise RuntimeError('Velocity stopped during startup')
                if 'UniversalMeteor Velocity host running' in output and 'Listening on' in output:break
                time.sleep(.25)
            else:raise TimeoutError('Velocity did not report a running Meteor host')
            response=ping(port)
            assert 'version' in response and 'description' in response,response
            print('Loopback status JSON:',json.dumps(response,ensure_ascii=False))
            # The host mounts the actual Velocity Brigadier gateway. An invalid
            # Meteor route must be handled by Meteor, not the proxy's unknown-root error.
            proc.stdin.write(b'meteor\n');proc.stdin.flush()
            limit=time.monotonic()+10
            while time.monotonic()<limit:
                output=logfile.read_text(errors='replace')
                if 'Usage: /meteor <Meteor command>' in output:break
                if proc.poll() is not None:raise RuntimeError('Velocity stopped while checking commands')
                time.sleep(.15)
            else:raise TimeoutError('Velocity did not execute the Meteor Brigadier gateway')
            proc.stdin.write(b'shutdown\n');proc.stdin.flush()
            proc.wait(timeout=20)
            assert proc.returncode==0,proc.returncode
            output=logfile.read_text(errors='replace')
            assert 'Meteor shutdown blocked' not in output
            print('PASS: actual Velocity boot, Meteor host, native protocol status ping, Brigadier gateway and graceful shutdown.')
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:proc.wait(10)
                except subprocess.TimeoutExpired:proc.kill();proc.wait()
            if args.log:
                args.log.parent.mkdir(parents=True,exist_ok=True)
                shutil.copy2(logfile,args.log)
