#!/usr/bin/env python3
"""
Construit assets/i18n/<lang>.txt à partir de tools/i18n/<lang>.lines :
une traduction par ligne, dans l'ordre des clés données par i18n_keys.py.
Les espaces / « \\n » en début et fin de clé sont recopiés automatiquement.
"""
import re, subprocess, sys, os
here = os.path.dirname(os.path.abspath(__file__))
root = os.path.dirname(here)
keys = subprocess.run([sys.executable, os.path.join(here, 'i18n_keys.py')], cwd=root,
                      capture_output=True, text=True).stdout.split('\n')
keys = [k for k in keys if k != '']
os.makedirs(os.path.join(root, 'assets/i18n'), exist_ok=True)
for name in sorted(os.listdir(os.path.join(here, 'i18n'))):
    if not name.endswith('.lines'): continue
    lang = name[:-6]
    tr = [l.rstrip('\n') for l in open(os.path.join(here, 'i18n', name), encoding='utf-8')]
    tr = [l for l in tr if not l.startswith('#')]
    while tr and tr[-1] == '': tr.pop()
    if len(tr) != len(keys):
        sys.exit('%s : %d lignes pour %d clés' % (name, len(tr), len(keys)))
    out = ['# JossLink — %s (généré par tools/i18n_build.py)' % lang, '']
    for k, t in zip(keys, tr):
        pre = re.match(r'^(?:\s|\\n)*', k).group(0)
        suf = re.search(r'(?:\s|\\n)*$', k).group(0)
        t = re.sub(r'^(?:\s|\\n)*|(?:\s|\\n)*$', '', t)
        out += [k, pre + t + suf, '']
    open(os.path.join(root, 'assets/i18n', lang + '.txt'), 'w', encoding='utf-8').write('\n'.join(out))
    print(lang, len(keys))
