#!/usr/bin/env python3
"""Audit a local Maven repository staged by deploy; never deploy to a remote repository.
Usage: python tools/verify-publication.py /absolute/local/stage [--integrations] [--experimental] [--future] [--docs]
"""
import argparse
import hashlib
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

ROOT=Path(__file__).resolve().parents[1]
N={'m':'http://maven.apache.org/POM/4.0.0'}
GROUP='me.blueslime.meteor'
VERSION=ET.parse(ROOT/'build/meteor-parent/pom.xml').getroot().findtext('m:version',namespaces=N)
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('stage',type=Path)
for option in ('integrations','experimental','future','docs','relocations'):
    parser.add_argument('--'+option,action='store_true')
args=parser.parse_args()
stage=args.stage.resolve()
assert stage.is_dir(),f'Missing staging repository: {stage}'
enabled={p for p in ('integrations','experimental','future') if getattr(args,p)}
def children(root,path): return root.findall(path,N)
def reactor():
    work=[ROOT/'pom.xml'];seen=set()
    while work:
        path=work.pop().resolve()
        assert path not in seen, f'Duplicate reactor path: {path}'
        seen.add(path)
        x=ET.parse(path).getroot()
        a=x.findtext('m:artifactId',namespaces=N)
        modules=children(x,'m:modules/m:module')
        for p in children(x,'m:profiles/m:profile'):
            if p.findtext('m:id',namespaces=N) in enabled:
                modules += children(p,'m:modules/m:module')
        work += [path.parent/m.text.strip()/'pom.xml' for m in modules]
        yield a,path,x.findtext('m:packaging',default='jar',namespaces=N)

def material(artifact,ext,classifier=None):
    folder=stage.joinpath(*GROUP.split('.'),artifact,VERSION)
    if VERSION.endswith('-SNAPSHOT'):
        metadata=ET.parse(folder/'maven-metadata.xml').getroot()
        rows=metadata.findall('versioning/snapshotVersions/snapshotVersion')
        row=[v for v in rows if v.findtext('extension')==ext and v.findtext('classifier')==classifier]
        assert len(row)==1, f'Missing or ambiguous {artifact}:{ext}:{classifier}'
        value=row[0].findtext('value')
    else: value=VERSION
    suffix='-'+classifier if classifier else ''
    f=folder/f'{artifact}-{value}{suffix}.{ext}'
    assert f.is_file(),f'Artifact missing: {f}'
    assert f.stat().st_size>0,f'Empty artifact: {f}'
    for algo in ('sha1','md5','sha256','sha512'):
        digest=f.with_name(f.name+'.'+algo)
        if digest.exists():
            assert hashlib.new(algo,f.read_bytes()).hexdigest()==digest.read_text().split()[0].lower(),f'Checksum mismatch: {f}'
    return f

plugins={
    'paper-adapter':('plugin.yml','me/blueslime/meteor/paper/adapter/MeteorPaperPlugin.class'),
    'spigot-adapter':('plugin.yml','me/blueslime/meteor/spigot/adapter/MeteorSpigotPlugin.class'),
    'folia-adapter':('plugin.yml','me/blueslime/meteor/folia/adapter/MeteorFoliaPlugin.class'),
    'bungeecord-extensions':('bungee.yml','me/blueslime/meteor/bungeecord/extensions/MeteorBungeePlugin.class'),
    'velocity-extensions':('velocity-plugin.json','me/blueslime/meteor/velocity/extensions/MeteorVelocityPlugin.class'),
    'hytale-backend-plugin':('manifest.json','me/blueslime/meteor/hytale/plugin/MeteorHytalePlugin.class')
}
def check_zip(path):
    z=zipfile.ZipFile(path)
    assert z.testzip() is None, f'Corrupt ZIP: {path}'
    assert len(z.namelist())==len(set(z.namelist())),f'Duplicate ZIP entry: {path}'
    return z

classes={}; jars=0; poms=0; docs=0; plug=0
for artifact,pom,pack in reactor():
    deployed=material(artifact,'pom')
    x=ET.parse(deployed).getroot()
    assert x.findtext('m:artifactId',namespaces=N)==artifact
    poms+=1
    if pack!='jar': continue
    path=material(artifact,'jar')
    with check_zip(path) as z:
        jars+=1
        owned=[n for n in z.namelist() if n.endswith('.class') and n.startswith('me/blueslime/meteor/')]
        if any(p.is_file() for p in (pom.parent/'src/main/java').rglob('*.java')):
            assert owned, f'Nonempty source module published empty: {artifact}'
        for n in owned:
            raw=z.read(n)
            assert raw[:4]==b'\xca\xfe\xba\xbe' and int.from_bytes(raw[6:8],'big')==69,f'Wrong Java bytecode: {artifact}/{n}'
            assert n not in classes, f'Duplicate class owner: {n} ({classes.get(n)} vs {artifact})'
            classes[n]=artifact
    if args.docs and any(p.is_file() for p in (pom.parent/'src/main/java').rglob('*.java')):
        with check_zip(material(artifact,'jar','sources')) as zz:
            assert any(n.endswith('.java') for n in zz.namelist()),f'Empty source JAR {artifact}'
        with check_zip(material(artifact,'jar','javadoc')) as zz:
            assert 'index.html' in zz.namelist(),f'Missing API index {artifact}'
        docs+=1
    if artifact in plugins:
        desc,main=plugins[artifact]
        with check_zip(material(artifact,'jar','plugin')) as zz:
            names=set(zz.namelist())
            assert desc in names and main in names,f'Missing plugin entry point: {artifact}'
            assert not any(n.startswith(('org/bukkit/','io/papermc/paper/','com/velocitypowered/api/','net/md_5/bungee/api/plugin/','com/hypixel/hytale/','ru/hytalemodding/lineage/')) and n.endswith('.class') for n in names),f'Server SDK leaked into {artifact}'
        plug+=1
aliases=0
if args.relocations:
    expected={'implements':'container-runtime','color-api':'meteor-v3-compat','utilities':'meteor-v3-compat'}
    for old,new in expected.items():
        f=material(old,'pom')
        relocation=ET.parse(f).getroot().find('m:distributionManagement/m:relocation',N)
        assert relocation is not None and relocation.findtext('m:artifactId',namespaces=N)==new,f'Incorrect relocation {old}'
        assert relocation.findtext('m:version',namespaces=N)==VERSION,f'Unexpected compatibility version {old}'
        assert not list(f.parent.glob('*.jar')),f'Relocation must be POM-only: {old}'
        aliases+=1
print(f'PASS: {poms} POMs, {jars} ordinary JARs, {len(classes)} unique Java 25 class owners, {docs} doc/source pairs, {plug} shaded plugin entry points, {aliases} POM-only relocations.')
