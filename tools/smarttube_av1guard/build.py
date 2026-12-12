#!/usr/bin/env python3
"""Build a side-by-side SmartTube 32.70 AV1 row-guard APK. Never installs it."""
import argparse
import hashlib
import pathlib
import re
import shutil
import subprocess
import tempfile
import zipfile
from axml import patch_manifest

ROOT = pathlib.Path(__file__).resolve().parent
OLD = 'org.smarttube.beta'
NEW = 'org.smarttube.beta.av1guard'
SOURCE_SHA256 = '7db8a10f97a65bc5507e5c966c14af7daccc9e592e779ebc311be0d66af090f8'


def run(*args):
    subprocess.run(list(map(str,args)),check=True)


def patch(tree):
    atom = tree/'smali_classes2/com/google/android/exoplayer2/extractor/mp4/AtomParsers.smali'
    text = atom.read_text()
    # Exact 32.70 hook: v0=ParsableByteArray; v12=sample-entry height.
    anchor = '    const-string v7, "video/av01"\n'
    assert text.count(anchor) == 1
    text = text.replace(anchor,
            '    invoke-static {v0, v12}, Lav1guard/Av1Guard;->check(Lcom/google/android/exoplayer2/util/ParsableByteArray;I)V\n\n'+anchor)
    atom.write_text(text)

    error = tree/'smali/com/liskovsoft/smartyoutubetv2/common/app/models/playback/controllers/ErrorFixerController.smali'
    text = error.read_text()
    anchor = '.method public onEngineError(IILjava/lang/Throwable;)V\n    .locals 4\n'
    assert text.count(anchor) == 1
    hook = '''
    invoke-static {p0, p3}, Lav1guard/Recovery;->onError(Lcom/liskovsoft/smartyoutubetv2/common/app/models/playback/BasePlayerController;Ljava/lang/Throwable;)I
    move-result v0
    if-eqz v0, :av1guard_normal_error
    const/4 v1, 0x1
    if-ne v0, v1, :av1guard_handled
    iget-object v0, p0, Lcom/liskovsoft/smartyoutubetv2/common/app/models/playback/controllers/ErrorFixerController;->mVideoLoaderController:Lcom/liskovsoft/smartyoutubetv2/common/app/models/playback/controllers/VideoLoaderController;
    if-eqz v0, :av1guard_handled
    invoke-virtual {v0}, Lcom/liskovsoft/smartyoutubetv2/common/app/models/playback/controllers/VideoLoaderController;->restartEngine()V
    :av1guard_handled
    return-void
    :av1guard_normal_error
'''
    error.write_text(text.replace(anchor,anchor+hook))
    # Keep provider lookups and BuildConfig.APPLICATION_ID in sync with manifest.
    # Only package-string constants; no class names or remote URLs are rewritten.
    changed_dex = {'smali','smali_classes2'}
    for path in tree.glob('smali*/**/*.smali'):
        original = path.read_text()
        changed = re.sub(r'(const-string(?:/jumbo)? [vp]\d+, ")'+re.escape(OLD)+r'((?:\.[^"\n]*)?")',
                         lambda m:m[1]+NEW+m[2],original)
        if original != changed:
            path.write_text(changed)
            changed_dex.add(path.relative_to(tree).parts[0])
    return changed_dex


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk',type=pathlib.Path)
    parser.add_argument('--sdk',type=pathlib.Path,default=pathlib.Path.home()/'.local/opt/android-sdk')
    parser.add_argument('--output',type=pathlib.Path,default=ROOT/'build/smarttube_32.70_av1guard.apk')
    args = parser.parse_args()
    if hashlib.sha256(args.apk.read_bytes()).hexdigest() != SOURCE_SHA256:
        raise SystemExit('Unsupported base APK: hooks are verified only for the captured SmartTube 32.70 APK')
    android = args.sdk/'platforms/android-28/android.jar'
    bt = args.sdk/'build-tools/34.0.0'
    assert android.exists()
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='smarttube-av1guard-') as folder:
        work = pathlib.Path(folder)
        tree = work/'app'
        run('apktool','d','-r','-o',tree,args.apk)
        changed = patch(tree)
        classes = work/'classes'
        classes.mkdir()
        sources = list((ROOT/'src').rglob('*.java'))+list((ROOT/'tests/stubs').rglob('*.java'))
        run('javac','-source','8','-target','8','-nowarn','-bootclasspath',android,'-d',classes,*sources)
        dex = work/'helper'
        dex.mkdir()
        run(bt/'d8','--release','--min-api','28','--lib',android,'--output',dex,
            *sorted((classes/'av1guard').glob('*.class')))
        replacements = {}
        for directory in sorted(changed):
            name = 'classes.dex' if directory == 'smali' else directory.replace('smali_','')+'.dex'
            dest = work/name
            run('smali','assemble',tree/directory,'-o',dest)
            replacements[name] = dest.read_bytes()
        with zipfile.ZipFile(args.apk) as source:
            # Resource table and all resources remain byte-identical.
            names = set(source.namelist())
            helper_idx = 2
            while f'classes{helper_idx}.dex' in names: helper_idx += 1
            replacements[f'classes{helper_idx}.dex'] = (dex/'classes.dex').read_bytes()
            manifest = patch_manifest(source.read('AndroidManifest.xml'),OLD,NEW,'SmartTube AV1 Guard')
            unsigned = work/'unsigned.apk'
            with zipfile.ZipFile(unsigned,'w') as target:
                for info in source.infolist():
                    if info.filename.startswith('META-INF/') and (info.filename.endswith(('.RSA','.DSA','.EC','.SF'))
                            or info.filename == 'META-INF/MANIFEST.MF'):
                        continue
                    if info.filename == 'stamp-cert-sha256': continue
                    data = manifest if info.filename == 'AndroidManifest.xml' else replacements.pop(info.filename,source.read(info))
                    target.writestr(info,data)
                for name,data in replacements.items(): target.writestr(name,data,compress_type=zipfile.ZIP_DEFLATED)
        aligned = work/'aligned.apk'
        run(bt/'zipalign','-p','-f','4',unsigned,aligned)
        key = ROOT/'build/av1guard.keystore'
        if not key.exists():
            run('keytool','-genkeypair','-keystore',key,'-alias','av1guard','-keyalg','RSA','-keysize','2048',
                '-validity','3650','-storepass','av1guard','-keypass','av1guard','-dname','CN=Local AV1 Guard')
        run(bt/'apksigner','sign','--ks',key,'--ks-pass','pass:av1guard','--out',args.output,aligned)
        run(bt/'apksigner','verify','--verbose',args.output)
        with zipfile.ZipFile(args.apk) as original, zipfile.ZipFile(args.output) as built:
            assert original.read('resources.arsc') == built.read('resources.arsc')
        print('Built',args.output)
        print('Source SHA256',hashlib.sha256(args.apk.read_bytes()).hexdigest())
        print('Output SHA256',hashlib.sha256(args.output.read_bytes()).hexdigest())


if __name__ == '__main__': main()
