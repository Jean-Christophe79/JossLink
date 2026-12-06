#!/usr/bin/env python3
"""Liste les textes à traduire (clés françaises) trouvés dans src/, un par ligne."""
import re, glob
keys = []
for f in sorted(glob.glob('src/com/drumseq/app/*.java')):
    s = open(f, encoding='utf-8').read()
    for m in re.finditer(r'(?<![A-Za-z_])(?:L\.)?[tf]\(\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)', s):
        lits = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
        k = ''.join(lits).replace('\\"', '"')
        if k not in keys: keys.append(k)
    # tableaux traduits via tr(...)
    m = re.search(r'OUTPUT_MODES = \{(.*?)\};', s, re.S)
    if m:
        for k in re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1)):
            if k not in keys: keys.append(k)
for k in keys: print(k)
