#!/usr/bin/env python3
"""Resolve injected helper's app references against actual APK smali, not stubs."""
import argparse
import pathlib
import re
import subprocess
import tempfile
import zipfile


def validate_api(original_tree, helper_tree):
    classes = {}
    for path in original_tree.glob('smali*/**/*.smali'):
        text = path.read_text()
        declaration = re.search(r'^\.class .* (L[^;]+;)$',text,re.M)
        if declaration:
            classes[declaration[1]] = text

    def resolve(cls, signature, field=False, visited=None):
        visited = set() if visited is None else visited
        if cls in visited or cls not in classes: return False
        visited.add(cls)
        text = classes[cls]
        prefix = 'field' if field else 'method'
        if re.search(r'^\.'+prefix+r' [^\n]* '+re.escape(signature)+r'(?: =[^\n]*)?$',text,re.M):
            return True
        if signature.startswith('<init>'): return False
        parents = re.findall(r'^\.(?:super|implements) (L[^;]+;)$',text,re.M)
        return any(resolve(p,signature,field,visited) for p in parents)

    references = set()
    for path in helper_tree.rglob('*.smali'):
        text = path.read_text()
        for line in text.splitlines():
            if re.match(r'\s*invoke-',line):
                match=re.search(r'(Lcom/(?:google/android/exoplayer2|liskovsoft)/[^;]+;)->([^\s,]+)',line)
                if match: references.add((match[1],match[2],False))
            elif re.match(r'\s*[is](?:get|put)',line):
                match=re.search(r'(Lcom/(?:google/android/exoplayer2|liskovsoft)/[^;]+;)->([^\s,]+)',line)
                if match: references.add((match[1],match[2],True))
    assert references,'No helper references inspected'
    missing=[f'{c}->{m}' for c,m,f in sorted(references) if not resolve(c,m,f)]
    assert not missing,'Unresolved actual APK APIs: '+repr(missing)
    print(f'PASS: {len(references)} injected method/field references resolve against the actual app DEX')


def main():
    args=argparse.ArgumentParser(description=__doc__)
    args.add_argument('original',type=pathlib.Path)
    args.add_argument('patched',type=pathlib.Path)
    a=args.parse_args()
    with tempfile.TemporaryDirectory(prefix='av1guard-api-') as name:
        work=pathlib.Path(name)
        subprocess.run(['apktool','d','-r','-o',str(work/'original'),str(a.original)],check=True,
                       stdout=subprocess.DEVNULL)
        helper_count=0
        with zipfile.ZipFile(a.original) as original,zipfile.ZipFile(a.patched) as patched:
            assert original.read('resources.arsc')==patched.read('resources.arsc')
            additions=[n for n in patched.namelist() if re.fullmatch(r'classes\d*\.dex',n)
                       and n not in original.namelist()]
            assert len(additions)==1,additions
            helper_dex=work/'helper.dex'
            helper_dex.write_bytes(patched.read(additions[0]))
        subprocess.run(['baksmali','d',str(helper_dex),'-o',str(work/'helper')],check=True)
        for p in (work/'helper').rglob('*.smali'):
            assert p.relative_to(work/'helper').parts[0]=='av1guard',p
            helper_count+=1
        assert helper_count==5,helper_count
        validate_api(work/'original',work/'helper')


if __name__=='__main__': main()
