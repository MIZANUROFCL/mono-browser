#!/usr/bin/env python3
"""Convert Lucide SVG icons (ISC licence) to Android vector drawables.

usage: icons.py <lucide icons dir> <res/drawable dir>
"""
import re, sys, pathlib
import xml.etree.ElementTree as ET

NAMES = """camera contact arrow-left arrow-right house menu search plus x star bookmark history download share-2 moon sun monitor
venetian-mask image-off shield shield-check text-search book-open languages power code radar
crosshair printer smartphone a-large-small cookie file-code info maximize wrench trash-2 pencil folder folder-plus
chevron-right rotate-cw lock lock-open globe ellipsis-vertical link copy external-link image file file-text film music
package check upload archive palette volume-2 square clipboard-paste arrow-up-left wind circle-x database
list-plus chevron-up chevron-down user-round-cog key-round square-stack type gauge qr-code eye pause play minus
chevrons-down log-out settings-2 ban eye-off bell-off
compass leaf chart-column globe-lock ungroup headphones hard-drive
puzzle zap mic fingerprint glasses pin pin-off copy-plus store layers clock layout-grid circle-arrow-up message-square-warning flag scan-qr-code highlighter image-down volume-x""".split()

def f(e, k, d=0.0): return float(e.get(k, d))

def path(e):
    t = e.tag.split('}')[1]
    if t == 'path': return e.get('d')
    if t == 'line': return f"M{f(e,'x1')} {f(e,'y1')}L{f(e,'x2')} {f(e,'y2')}"
    if t in ('polyline', 'polygon'):
        n = re.findall(r'-?[\d.]+', e.get('points'))
        return 'M' + 'L'.join(f'{a} {b}' for a, b in zip(n[::2], n[1::2])) + ('z' if t == 'polygon' else '')
    if t in ('circle', 'ellipse'):
        rx, ry = f(e, 'rx', e.get('r', 0)), f(e, 'ry', e.get('r', 0))
        return f"M{f(e,'cx')-rx} {f(e,'cy')}a{rx} {ry} 0 1 0 {2*rx} 0a{rx} {ry} 0 1 0 {-2*rx} 0z"
    if t == 'rect':
        x, y, w, h = (f(e, k) for k in ('x', 'y', 'width', 'height'))
        r = f(e, 'rx', e.get('ry', 0))
        return (f"M{x+r} {y}h{w-2*r}a{r} {r} 0 0 1 {r} {r}v{h-2*r}a{r} {r} 0 0 1 {-r} {r}h{2*r-w}"
                f"a{r} {r} 0 0 1 {-r} {-r}v{2*r-h}a{r} {r} 0 0 1 {r} {-r}z")
    raise ValueError(t)

src, out = map(pathlib.Path, sys.argv[1:])
for n in NAMES:
    paths = ''.join(f'''
    <path android:pathData="{path(e)}" android:strokeColor="#000" android:strokeWidth="1.6" android:strokeLineCap="round" android:strokeLineJoin="round" />'''
                    for e in ET.parse(src / f'{n}.svg').getroot())
    (out / f"ic_{n.replace('-', '_')}.xml").write_text(f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">{paths}
</vector>
''')
