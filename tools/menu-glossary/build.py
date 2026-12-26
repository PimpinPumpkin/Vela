"""Builds menu-glossary.tsv: Open Food Facts taxonomies (ODbL) + JMdict food field and CC-CEDICT food words (CC BY-SA) + the hand list curated.py.

Run it in a folder holding these downloads under off/, then copy the file to core/src/main/resources/app/vela/core/data/:
  https://static.openfoodfacts.org/data/taxonomies/food_ingredients.txt  -> off/taxonomies_food_ingredients.txt
  https://static.openfoodfacts.org/data/taxonomies/food_categories.txt   -> off/taxonomies_food_categories.txt
  http://ftp.edrdg.org/pub/Nihongo/JMdict_e.gz                           -> off/JMdict_e.gz
  https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz -> off/cedict.gz
"""
import re,gzip,collections
from curated import N,M
LANG='zh ja ko th vi fr it es de tr ar'.split(); R={l:collections.OrderedDict() for l in LANG}
def norm(s): return ''.join(c for c in s.lower() if c.isalpha() or __import__('unicodedata').category(c) in('Mn','Mc'))
def put(l,t,e,hand=False):
    t=t.strip();e=e.strip(); k=norm(t)
    if not k or '\t' in t+e or k==norm(e): return
    if k not in R[l]: R[l][k]=(t,e,hand)
S={}
for l in gzip.open('off/cedict.gz','rt',encoding='utf-8'):
    m=re.match(r'(\S+) (\S+) \[',l)
    if m and len(m[1])==len(m[2])==1 and m[1]!=m[2]: S.setdefault(m[1],m[2])
def simp(t): return ''.join(S.get(c,c) for c in t)
for l,s in N.items():
    for x in s.split('|'):
        t,e=x.split('='); put(l,t,e,True)
        if l=='zh': put(l,simp(t),e,True)
for r in list(M['zh']):
    if simp(r[0])!=r[0]: M['zh'].append((simp(r[0]),)+tuple(r[1:]))
hand={l:len(R[l]) for l in LANG}
cand=[]
for f in('off/taxonomies_food_ingredients.txt','off/taxonomies_food_categories.txt'):
    for b in open(f,encoding='utf-8').read().split('\n\n'):
        L={}
        for x in b.splitlines():
            m=re.match(r'([a-z]{2,3}): *(.+)',x)
            if m: L.setdefault(m[1],[y.strip() for y in m[2].split(',')])
        if 'en' in L: cand.append((sum(k in L for k in LANG),L))
cand.sort(key=lambda t:-t[0])
BAD=re.compile(r'(?i)frozen|canned|\be\d|flour|extract|powder|substitut|product|acid|starch|with |without|based|organic|dehydrat|concentrat|prepar|packag|from |sterili|pasteuri|\d')
for n,L in cand:
    e=L['en'][0]
    if BAD.search(e) or len(e.split())>3: continue
    for l in LANG:
        if l in L and len(R[l])<hand[l]+260:
            for t in L[l][:2]:
                if 2<=len(t)<=28 and len(t.split())<=3 and not re.search(r'\d|[()]',t): put(l,t,e[0].upper()+e[1:])
# JMdict: entries of the food field
x=gzip.open('off/JMdict_e.gz','rt',encoding='utf-8').read(); c=0
for m in re.finditer(r'<entry>(.*?)</entry>',x,re.S):
    b=m[1]
    if '&food;' not in b or 'pri>' not in b: continue
    s=[y for y in re.findall(r'<sense>(.*?)</sense>',b,re.S) if '&food;' in y][0]; g=re.findall(r'<gloss[^>]*>([^<]+)',s)
    if not g: continue
    e=re.sub(r'\s*\(.*?\)','',g[0]).strip()
    if not e or len(e.split())>4: continue
    for w in re.findall(r'<(?:keb|reb)>([^<]+)',b)[:2]:
        if len(w)>=2 and c<220: put('ja',w,e[0].upper()+e[1:]); c+=1
FOODW=re.compile(r'(?i)^(?:(?:\w+[ -]){0,3})(?:soup|noodles?|dumplings?|tofu|fish|shrimps?|prawns?|crab|beef|pork|chicken|duck|goose|mutton|lamb|cabbage|spinach|mushrooms?|beans?|eggplant|radish|melon|gourd|congee|porridge|cake|buns?|sauce|clams?|oysters?|mussels?|squid|octopus|eel|carp|bass|scallops?|tripe|sausage|egg|rice|pancake|tea|liquor|wine|beer|juice|lettuce|celery|leeks?|garlic|ginger|pepper|yam|taro|lotus root|bamboo shoots?)$')
c=0
for l in gzip.open('off/cedict.gz','rt',encoding='utf-8'):
    m=re.match(r'(\S+) (\S+) \[.*?\] /(.+)/',l)
    if not m or c>=320: continue
    e=re.sub(r'\s*\(.*?\)','',m[3].split('/')[0].split(';')[0]).strip()
    if FOODW.match(e) and 2<=len(m[1])<=5 and 'variant' not in m[3]:
        for t in {m[1],m[2]}: put('zh',t,e[0].upper()+e[1:])
        c+=1
with open('menu-glossary.tsv','w',encoding='utf-8',newline='\n') as o:
    o.write('# Menu words for the photo translation. Sources: Open Food Facts taxonomies (ODbL), JMdict and CC-CEDICT (CC BY-SA), and a hand-made list.\n# language, printed, English; a fourth column is what the translator wrongly writes for the printed word inside a longer line.\n')
    for l in LANG:
        for t,e,h in R[l].values(): o.write(f'{l}\t{t}\t{e}\n')
        for t,w,e in M.get(l,[]): o.write(f'{l}\t{t}\t{e}\t{w}\n')
print({l:(hand[l],len(R[l]),len(M.get(l,[]))) for l in LANG})
