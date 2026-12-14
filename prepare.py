#!/usr/bin/env python3
"""Clone the README's documented v1 tag; inject a separate app module without modifying the SDK."""
import argparse, pathlib, re, shutil, subprocess
ROOT = pathlib.Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument('--upstream', type=pathlib.Path, default=ROOT/'upstream', help='Existing verified upstream checkout, or clone destination')
parser.add_argument('--ref', default='v1', help='Upstream git tag/branch to clone (default v1)')
a = parser.parse_args()
p = a.upstream.resolve()
if not p.exists():
    subprocess.run(['git','clone','--depth','1','--branch',a.ref,'https://github.com/HuberHaYu/Xiaomi-SuperIsland-Playground.git',str(p)],check=True)
if not (p/'island-super-island'/'build.gradle.kts').is_file():
    raise SystemExit('Upstream SDK module not found. Check the checkout.')
print('Upstream commit:', subprocess.check_output(['git','-C',str(p),'rev-parse','HEAD'],text=True).strip())
source = p/'island-super-island'/'src'/'main'
imports=[]
for name in ('IslandClient','IslandDraftBuilder'):
    matches=set()
    for file in list(source.rglob('*.kt'))+list(source.rglob('*.java')):
        contents=file.read_text(encoding='utf-8')
        if re.search(r'\b(?:class|object|interface)\s+'+name+r'\b',contents):
            m=re.search(r'^\s*package\s+([\w.]+)',contents,re.M)
            if m: matches.add(m.group(1)+'.'+name)
    if len(matches)!=1: raise SystemExit(f'Cannot uniquely resolve {name}: {matches}. Inspect upstream before compiling.')
    imports.append('import '+next(iter(matches)))
module=p/'fusion'
if module.exists() and not (module/'.fusion-generated').exists(): raise SystemExit('Refusing to overwrite existing unrelated fusion module')
if module.exists(): shutil.rmtree(module)
shutil.copytree(ROOT/'fusion', module)
(module/'.fusion-generated').touch()
template=module/'src/main/java/com/example/islandfusion/IslandBridge.kt.in'
template.with_suffix('').write_text(template.read_text(encoding='utf-8').replace('@SDK_IMPORTS@','\n'.join(imports)),encoding='utf-8')
template.unlink()
settings=p/'settings.gradle.kts'
contents=settings.read_text(encoding='utf-8')
if 'include(":fusion")' not in contents:
    with settings.open('a',encoding='utf-8') as f: f.write('\ninclude(":fusion")\n')
print('Prepared:', p)
print('Run gradlew :fusion:assembleDebug in the prepared checkout.')
