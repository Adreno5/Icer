"""Resolve a local Java Edition client. No account, downloads, world saves or resource packs."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import uuid
from contextlib import contextmanager
import zipfile

HERE = Path(__file__).resolve().parent
SITE = HERE.parent
DEFAULT = Path(os.environ.get('ICER_MINECRAFT', r'D:\Minecraft\.minecraft'))
CUBES = dict(ice='ice', blue='blue_ice', packed='packed_ice', ground='deepslate_tiles',
             block='oxidized_copper', magma='magma_block', soul='soul_sand')
SPRITES = dict(boat='entity/boat/oak', water='block/water_still', flow='block/water_flow',
               bubble='particle/bubble', down='particle/bubble_white')
MODELS = dict(candles='white_candle_two_candles', cake='cake', bars='iron_bars_post',
              bars_ends='iron_bars_post_ends', web='cobweb')


def client(home: Path, version: str | None = None) -> Path:
    if home.is_file() and home.suffix.lower() == '.jar':
        return home
    versions = home / 'versions'
    for name in ([version] if version else ['26.3-Fabric', '26.3']):
        jar = versions / name / (name + '.jar')
        if jar.is_file():
            return jar
    raise FileNotFoundError(f'找不到 MC 26.3 客户端。请用 --minecraft 指定 .minecraft 目录或客户端 JAR 文件。{home}')


def bake(jar: Path, dest: Path) -> dict:
    meta = json.loads(jar.with_suffix('.json').read_text('utf-8-sig'))
    libraries = jar.parents[2] / 'libraries'
    paths = [jar]
    for lib in meta['libraries']:
        rel = lib.get('downloads', {}).get('artifact', {}).get('path')
        if rel and (libraries / rel).is_file() and 'natives-' not in rel:
            paths.append(libraries / rel)
    java = os.environ.get('ICER_JAVA') or shutil.which('java')
    if not java:
        raise RuntimeError('读取原版船模型需要 JDK 26。请设置 ICER_JAVA 为 java.exe 路径。')
    output = dest / 'boat.json'
    proc = subprocess.run([java, '-Djava.awt.headless=true', '-cp', os.pathsep.join(map(str, paths)),
                           str(HERE / 'ReadBoat.java'), str(output)], cwd=dest,
                          creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0),
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
    if proc.returncode or not output.is_file():
        raise RuntimeError('无法读取原版船体，请检查 JDK 26 和客户端依赖。\n' +
                           proc.stdout.decode('utf8', 'replace')[-3000:])
    return json.loads(output.read_text('utf8'))


@contextmanager
def scratch(target: Path):
    # Inherit the parent ACL so both Python and the local JVM can read the staged files.
    path = target / ('extract-' + uuid.uuid4().hex)
    path.mkdir()
    try:
        yield path
    finally:
        shutil.rmtree(path)


def assets(jar: Path, target: Path) -> dict:
    target.mkdir(parents=True, exist_ok=True)
    manifest = target / 'models.json'
    key = hashlib.sha256(str((str(jar.resolve()), jar.stat().st_size, jar.stat().st_mtime_ns)).encode()
                         + Path(__file__).read_bytes() + (HERE / 'ReadBoat.java').read_bytes()).hexdigest()
    if manifest.is_file():
        current = json.loads(manifest.read_text('utf8'))
        if current.get('key') == key and all((target / (name+'.png')).is_file() for name in current['files']):
            return current
    with zipfile.ZipFile(jar) as archive, scratch(target) as temp:
        tmp = Path(temp)
        boat = bake(jar, tmp)
        files = dict(SPRITES)
        cubes = {}
        details = {}
        for label, name in {**CUBES, **MODELS}.items():
            textures, elements, seen = {}, None, set()
            ref = 'block/' + name
            while ref and ref not in seen:
                seen.add(ref)
                model = json.loads(archive.read('assets/minecraft/models/' + ref + '.json'))
                textures = {**model.get('textures', {}), **textures}
                elements = elements or model.get('elements')
                ref = model.get('parent', '').removeprefix('minecraft:')
            if not elements:
                raise ValueError(f'缺少方块模型 {name}')
            for elt in elements:
                for face in elt['faces'].values():
                    path = face['texture']
                    for _ in range(12):
                        if not path.startswith('#'):
                            break
                        path = textures[path[1:]]
                    path = path.removeprefix('minecraft:')
                    texture = label if label in CUBES else path.rsplit('/', 1)[-1]
                    files[texture] = path
                    face['texture'] = texture
            if label in CUBES:
                cubes[label] = elements
            else:
                details.setdefault(label.removesuffix('_ends'), []).extend(elements)
        frames = {}
        for name, path in files.items():
            rel = 'assets/minecraft/textures/' + path + '.png'
            (tmp / (name+'.png')).write_bytes(archive.read(rel))
            if rel+'.mcmeta' in archive.namelist():
                frames[name] = json.loads(archive.read(rel+'.mcmeta')).get('animation', {})
        data = dict(key=key, version=jar.stem, boat=boat, cubes=cubes, details=details, files=files, animation=frames)
        for name in files:
            (tmp / (name+'.png')).replace(target / (name+'.png'))
        (tmp / 'manifest').write_text(json.dumps(data, ensure_ascii=False), 'utf8')
        (tmp / 'manifest').replace(manifest)
        return data


def prepare(dest: Path, home: Path = DEFAULT, version: str | None = None) -> dict:
    dest = dest.resolve()
    if dest == SITE:
        raise ValueError("请使用独立的本地缓存目录。")
    info = assets(client(home, version), dest / 'mc')
    bundle = dest / 'icer-assets.json'
    if not bundle.exists() or bundle.stat().st_mtime_ns < (dest / 'mc/models.json').stat().st_mtime_ns:
        images = {name: 'data:image/png;base64,' + base64.b64encode(
            (dest / 'mc' / (name+'.png')).read_bytes()).decode('ascii') for name in info['files']}
        bundle.write_text(json.dumps(dict(info, images=images)), 'utf8')
    for name in ['index.html', 'transformer_policy.js', 'deep_workbench.js',
                 'vendor/tf.min.js', 'vendor/tf-backend-webgpu.min.js']:
        src, dst = SITE / name, dest / name
        dst.parent.mkdir(exist_ok=True)
        if not dst.exists() or dst.stat().st_mtime_ns != src.stat().st_mtime_ns or dst.stat().st_size != src.stat().st_size:
            shutil.copy2(src, dst)
    return info


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--minecraft', type=Path, default=DEFAULT)
    parser.add_argument('--version')
    args = parser.parse_args()
    data = prepare(args.destination, args.minecraft, args.version)
    print(data['version'], {k: len(p['vertices'])//3 for k, p in data['boat'].items()}, data['files'])
