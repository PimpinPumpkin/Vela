"""The tables of IndicSource (InspectionIndic.kt): the graded restaurants of Bangladesh and Nepal, read out of the authorities' PDF lists.

  python tools/inspect/build_indic.py read bd <folder>     bd_0.pdf (2025-26), bd_1.pdf (2025-26 again), bd_2.pdf (2024-25) from https://bfsa.gov.bd/ (grading lists) -> bd.json
  python tools/inspect/build_indic.py read np <folder>     np.pdf, "hotel categorization list", from https://dftqc.gov.np/ (notices) -> np.json
  python tools/inspect/build_indic.py map  bd|np <folder>  names, towns and outlines from OpenStreetMap -> <c>_osm.json, <c>_pl.json, <c>_adm.json
  python tools/inspect/build_indic.py table bd|np|kp <folder> -> indic_<c>.tsv.gz      (kp: see khyber())

The letters of both PDFs come out garbled as text, so the cells are read as pictures (tesserocr, with ben, nep and eng of tessdata_best in <folder>/td). Needs pymupdf, tesserocr, Pillow.
A row is left out when it could be taken for another place: see prep().
"""
import collections, glob, gzip, html, io, json, math, os, re, sys, time, unicodedata
from concurrent.futures import ProcessPoolExecutor

import requests

# --- the spoken form; IndicWords in Kotlin does the same
C=dict(zip('কখগঘঙচছজঝঞটঠডঢণতথদধনপফবভমযরলশষসহ',['k','kh','g','gh','ng','ch','ch','j','jh','n','t','th','d','dh','n','t','th','d','dh','n','p','f','b','v','m','j','r','l','sh','sh','s','h'])); C.update({'ড়':'r','ঢ়':'r','য়':'y','ৎ':'t','\u09dc':'r','\u09dd':'r','\u09df':'y'})
V=dict(zip('অআইঈউঊঋএঐওঔ',['o','a','i','i','u','u','ri','e','oi','o','ou'])); M={'া':'a','ি':'i','ী':'i','ু':'u','ূ':'u','ৃ':'ri','ে':'e','ৈ':'oi','ো':'o','ৌ':'ou'}
def dv(s):
    """Devanagari to Bengali: the two blocks stand 0x80 apart, letter for letter"""
    s=unicodedata.normalize('NFC',s).replace('\u0911','\u0913').replace('\u0949','\u094b').replace('\u0945','\u0947').replace('\u0950','\u0913\u092e').replace('\u0931','\u0930').replace('\u091e\u094d\u091c','\u0928\u094d\u091c')
    for c in '\u0915\u091c\u092b': s=s.replace(c+'\u093c',c)
    o=''
    for i,c in enumerate(s):
        k=ord(c)
        if c=='\u092f' and not (i and s[i-1]=='\u094d'): o+='\u09df'
        elif c=='\u0935': o+='\u09ac'
        elif c=='\u0902': o+='\u09a8\u09cd'
        elif 0x900<=k<0x964 or 0x966<=k<0x970: o+=chr(k+0x80)
        else: o+=c
    return o
VC={'a':'a','o':'a','e':'i','i':'i','y':'i','u':'u'}
def lat(s):
    s=unicodedata.normalize('NFC',s).replace('ড\u09bc','\u09dc').replace('ঢ\u09bc','\u09dd').replace('য\u09bc','\u09df').replace('\u200c','').replace('\u200d','').replace('ে\u09be','ো').replace('ক্ষ','খ').replace('গাঁও','গান').replace('গাও','গান').replace('গীও','গান').replace('গীাও','গান').replace('\u09cd\u200c','\u09cd')
    s=s.replace('ও\u09dfা','\ue000').replace('ও\u09dfে','\ue001'); o=[]
    for k,c in enumerate(s):
        n=s[k+1] if k+1<len(s) else ' '; p=s[k-1] if k else ' '
        if c=='\ue000': o.append('wa')
        elif c=='\ue001': o.append('we')
        elif c in C:
            if c=='য' and p=='্': o.append('a' if n not in M else ''); continue
            if c=='ব' and p=='্' and k>1 and s[k-2] not in 'মর': continue
            o.append(C[c]); 
            if n not in M and n!='্' and (n in C or n in 'ংঃ'): o.append('*')
        elif c in V: o.append(V[c])
        elif c in M: o.append(M[c])
        elif c=='ং': o.append('ng')
        elif '০'<=c<='৯': o.append(str(ord(c)-0x9e6))
        elif c in 'ঃঁ্\u09bc': pass
        else: o.append(c)
    return ''.join(o)
RE=[(a,b) for a,b in (('tion','shan'),('sion','shan'),('sch','sk'),('chr','kr'),('cch','C'),('tch','C'),('ch','C'),('ck','k'),('qu','k'),('x','ks'),('ph','f'),('gh','g'),('kh','k'),('jh','j'),('th','t'),('dh','d'),('bh','b'),('sh','s'),('ee','i'),('oo','u'),('ou','u'))]
def ph0(w):
    w=''.join(c for c in unicodedata.normalize('NFD',lat(w).lower()) if not '\u0300'<=c<='\u036f' and c not in "'\u2019")
    if re.search(r'\d',w): return re.sub(r'\W','',w)
    w=re.sub(r'(?<=[a-z]{2})ge$','j',w); w=re.sub(r'^x','j',w); w=re.sub(r'(?<=[aiou])e$','',w); w=re.sub(r'(?<=[a-z][^aeiou])e$','',w)
    w=w.replace('igh','ai')
    for a,b in RE: w=w.replace(a,b)
    w=re.sub(r'c(?=[eiy])','s',w).replace('c','k').replace('z','j').replace('q','k').replace('v','b').replace('ng','n')
    o=''
    for i,c in enumerate(w):
        if c=='w': c='' if i else 'u'
        elif c=='h' and i: c=''
        elif c=='y' and (i==0): c='i'
        elif c in VC: c=VC[c]
        elif c=='*' or c=='C' or c.isalpha(): pass
        else: c=''
        if c and not(o and o[-1]==c): o+=c
    return o
def cons(p): return re.sub(r'(.)\1+',r'\1',re.sub('[aiu*]','',p))
def eq0(a,b):
    if a==b: return True
    if a[:1].isdigit() or b[:1].isdigit() or cons(a)!=cons(b): return False
    n=len(b)+1; D=list(range(n)); D=[0]*n
    for j in range(1,n): D[j]=D[j-1]+(0 if b[j-1]=='*' else 1)
    for x in a:
        E=[D[0]+(0 if x=='*' else 1)]
        for j in range(1,n):
            y=b[j-1]; s=0 if x==y or (x=='*' and y in 'aiu') or (y=='*' and x in 'aiu') else 1
            E.append(min(D[j-1]+s,D[j]+(0 if x=='*' else 1),E[j-1]+(0 if y=='*' else 1)))
        D=E
    v=max(len(re.sub(r'\*','',a)),len(re.sub(r'\*','',b))); return D[-1]<=v*0.26 and (a[:1] in 'aiu')==(b[:1] in 'aiu')
_e={}
def ph(w): 
    if w not in _e: _e[w]=ph0(dv(w))
    return _e[w]
_q={}
def eq(a,b):
    if a==b: return True
    k=(a,b)
    if k not in _q: _q[k]=eq0(a,b)
    return _q[k]
SPL=re.compile(r"[^\w\u0900-\u0963\u0966-\u097f\u0980-\u09ff\u200c\u200d'\u2019]+")
LTD=re.compile(r"(प्रा|প্রা)\s*\.?\s*(लि|লি)\s*\.?|\b(pvt|private)\b\.?|\bltd\b\.?|\blimited\b|लिमिटेड|লিমিটেড|লিঃ",re.I)
def words(s): return [p for p in dict.fromkeys(ph(w) for w in SPL.split(LTD.sub(' ',s)) if w) if p]
KIND={k:[ph(w) for w in v.split()] for k,v in {
 'H':"hotel hotels হোটেল होटल होटेल",
 'R':"resort resorts রিসোর্ট रिसोर्ट",'S':"lodge lodges guest guesthouse inn homestay motel residency residential boarding লজ গেস্ট ইন মোটেল আবাসিক लज गेष्ट गेस्ट इन होमस्टे मोटेल",
 'E':"restaurant restaurants resturant restora restro resto kitchen sekuwa sekwa bhojanalaya bhansa bhanchha khaja khana thakali tandoori kabab kebab biryani biriyani chinese thai buffet dine dining রেস্টুরেন্ট রেষ্টুরেন্ট রেস্তোরা রেস্তোরাঁ রেঁস্তোরা কিচেন কাবাব বিরিয়ানি চাইনিজ থাই बाजेको रेस्टुरेन्ट रेष्टुरेन्ट रेस्ट्रो रेष्ट्रो किचेन सेकुवा भोजनालय भान्सा भान्छा खाजा खाना थकाली तन्दुरी",
 'C':"cafe coffee caffe ক্যাফে কফি क्याफे कफी",'F':"fast fastfood burger momo ফাস্ট ফাস্টফুড বার্গার फास्ट फास्टफुड बर्गर मोमो",'P':"pizza pizzeria পিজ্জা पिज्जा",
 'W':"sweets sweet sweetmeat misti mishti mistanno bhandar vandar suits সুইটস মিষ্টি মিষ্টান্ন ভান্ডার मिष्टान्न भण्डार मिठाई",'B':"bakery bakeries bekari confectionery বেকারী বেকারি কনফেকশনারী बेकरी"}.items()}
PLAIN=[ph(w) for w in "the and di de da of in at a by new co company food foods house center centre party palace bar grill lounge shop store corner point mini family special traditional ওয়ান দি দ্য এন্ড এন্ড্ ও নিউ মেসার্স ফুড ফুডস হাউজ হাউস সেন্টার পার্টি পাটি প্যালেস শপ কর্ণার কর্নার পয়েন্ট মিনি ঘর ঐতিহ্যবাহী এতিহ্যবাহী শাখা শোরুম কোং কোম্পানী एण्ड एन्ड एंड दि दी द न्यु न्यू तथा र को हाउस घर सेन्टर पार्टी प्यालेस बार कर्नर पोइन्ट फुड स्पा बुटिक फेमिली banquet spa boutique convention hall বনকুয়েট কনভেনশন হল town branch original authentic italian multi cuisine service highway হাইওয়ে हाइवे terminal টার্মিনাল".split()]
_g={}
def inn(p,L,n):
    if (p,n) not in _g: _g[p,n]=any(eq(p,x) for x in L)
    return _g[p,n]
def kinds(W): return {k for k,v in KIND.items() if any(inn(w,v,k) for w in W)}
def core(W,place=()):
    """(own words, words that are a place of the list)"""
    o=[]
    for w in W:
        if not w[0].isdigit() and not inn(w,PLAIN,'pl') and not any(inn(w,v,k) for k,v in KIND.items()) and not any(eqw(w,x) for x in o): o.append(w)
    t=lambda w:any(eqw(w,x) and (len(cons(w))>=4 or w.replace('*','a')==x.replace('*','a')) for x in place)
    return [w for w in o if not t(w)],[w for w in o if t(w)]
def size(L): return sum(len(cons(w)) for w in L)
def kindok(a,b): return not a or not b or bool(a&b) or ('H' in a and b&{'S','R','E'}) or ('H' in b and a&{'S','R','E'})
def eqw(a,b):
    if len(cons(a))<=2 and len(cons(b))<=2: 
        x=a.replace('*','a'); y=b.replace('*','a'); return x==y or (abs(len(a)-len(b))<=0 and eq(a,b) and sum(p!=q and '*' not in(p,q) for p,q in zip(a,b))==0)
    return eq(a,b)
def agree(A,Ka,B,Kb,wide=False,strict=False):
    """how well two names agree; 0 = they do not"""
    (a,pa),(b,pb)=A,B; both=sum(any(eqw(x,y) for y in pb) for x in pa); Ka=set(Ka); Kb=set(Kb)
    if not a and not b: return size(pa) if pa and both==len(pa)==len(pb) and Ka==Kb else 0
    if not a or not b: return 0
    s,l=(a,b) if len(a)<=len(b) else (b,a)
    if any(not any(eqw(x,y) for y in l) for x in s): return 0
    n=size(s); ex=len(l)-len(s)
    if len(s)==1 and strict and s[0] not in l: return 0
    if n<2 or ex>1 or (ex and (len(s)<2 or n<6)): return 0
    if (len(s)==1 or ex) and not kindok(Ka,Kb): return 0
    if n<3 and (ex or both!=max(len(pa),len(pb))): return 0
    if wide and len(s)==1 and (Ka^Kb)-{'H','E'}: return 0
    return n-ex+both+(Ka==Kb)
WEAK=[ph(w) for w in 'super hamro central asian asia green blue red golden royal star happy king queen city grand best dream friends friend good view garden village sky modern classic গ্রীন গ্রিন রয়েল স্টার হ্যাপি কিং सिटि ग्रिन ग्रीन रोयल स्टार'.split()]
km=lambda a,b,c,d:12742*math.asin(math.sqrt(math.sin(math.radians(c-a)/2)**2+math.cos(math.radians(a))*math.cos(math.radians(c))*math.sin(math.radians(d-b)/2)**2))

# --- where a row is
FW=re.compile('(রেস্টুরেন্ট|রেষ্টুরেন্ট|রেস্তোরাঁ|রেস্তোরা|রেঁস্তোরা|হোটেল|ক্যাফে|কিচেন|বেকারী|বেকারি|সুইটস|কনফেকশনারী|ফাস্টফুড|ফুড|Restaurant|restaurant|Cafe|Kitchen|হাউজ|হাউস|চাইনিজ|বিরিয়ানি|ভান্ডার)')
def split(c):
    c=re.sub('[“”"‘]','',c); p=re.split(r'[,।]',c,maxsplit=1); n=p[0]; a=p[1] if len(p)>1 else ''; m=list(FW.finditer(n))
    if m and len(n)-m[-1].end()>3 and len(words(n))>=3: a=n[m[-1].end():]+', '+a; n=n[:m[-1].end()]
    return n.strip(),a.strip(' ,')
ADM=[ph(w) for w in "gaunpalika nagarpalika municipality rural upazila district sadar union metropolitan city corporation paurashava pourashava thana zila गाउँपालिका नगरपालिका जिल्ला महानगरपालिका उपमहानगरपालिका উপজেলা জেলা ইউনিয়ন পৌরসভা সদর থানা সিটি কর্পোরেশন মহানগর মেট্রো".split()]
def adm(f,tags):
    o=[]
    for e in json.load(open(f,encoding='utf8')):
        t=e['tags']; b=e['bounds']; N={tuple(w for w in words(t[k]) if not inn(w,ADM,'adm')) for k in tags if t.get(k)}; N.discard(())
        if N: o.append((int(t['admin_level']),N,(b['minlat'],b['minlon'],b['maxlat'],b['maxlon']),t.get('name:en') or t.get('name'),[words(t[k]) for k in tags if t.get(k)]))
    return o
def big(b): return max(b[2]-b[0],b[3]-b[1])*111
def find(W,A,lv,inside=None):
    """the administrative area whose whole name stands in the words"""
    H=[(sum(map(len,n)),a) for a in A if a[0] in lv and (inside is None or (inside[0]<=(a[2][0]+a[2][2])/2<=inside[2] and inside[1]<=(a[2][1]+a[2][3])/2<=inside[3])) for n in a[1] if all(any(eq(x,w) for w in W) for x in n)]
    return max(H,key=lambda h:h[0])[1] if H else None
def circle(la,lo,r): return (la-r/111,lo-r/(111*math.cos(math.radians(la))),la+r/111,lo+r/(111*math.cos(math.radians(la))))
# Nepal: the listed towns (the start or a word of the address) -> the municipality's English name in OpenStreetMap and a point in it, because several share a name
TOWNS=[(r"बिर्तामोड","Birtamod",26.64,87.99),(r"बुढीगंगा","Budhiganga",26.55,87.3),(r"विराटनगर|बिराटनगर","Biratnagar",26.46,87.28),(r"इटहरी","Itahari",26.66,87.27),(r"धरान","Dharan",26.81,87.28),(r"मेचीनगर|काकरभिट्टा","Mechinagar",26.65,88.13),
(r"अर्जुनधारा|शनिश्वर","Arjundhara",26.69,88.0),(r"इलाम","Ilam",26.91,87.93),(r"बर्दिवास","Bardibas",27.0,85.9),(r"जनकपु","Janakpur",26.73,85.93),(r"मिथिला","Mithila",26.97,85.95),(r"वीरगंज","Birgunj",27.01,84.88),(r"जीतपुर|सिमरा","Jitpur Simara",27.16,84.98),
(r"निजगढ","Nijgadh",27.18,85.16),(r"सुनकोशी","Sunkoshi",27.33,85.98),(r"गोलान्जोर","Golanjor",27.27,86.03),(r"कमलामाई","Kamalamai",27.21,85.91),(r"च्छाकाम","Ichchhakamana",27.83,84.6),(r"ेनीघाट|रोराङ","Benighat Rorang",27.75,84.8),(r"गजुरी","Gajuri",27.78,84.89),
(r"भरतपुर","Bharatpur",27.68,84.43),(r"पोखरा","Pokhara",28.21,83.99),(r"रुपा गा","Rupa",28.15,84.15),(r"बागलुङ","Baglung",28.27,83.59),(r"व्यास|दमोली|दमौली","Byas",27.97,84.27),(r"बन्दीपुर","Bandipur",27.94,84.41),(r"म्याग्दे","Myagde",27.98,84.2),
(r"घोराही","Ghorahi",28.04,82.49),(r"तुलसीपुर","Tulsipur",28.13,82.3),(r"लमही","Lamahi",27.88,82.52),(r"चन्दननाथ","Chandannath",29.27,82.18),(r"सुर्खेत|वी\.न\.पा","Birendranagar",28.6,81.63),(r"जलेश्वर","Jaleswar",26.65,85.8),(r"शहिदलखन","Shahid Lakhan",27.92,84.6)]
def nepal(src='np.json',adm_='np_adm.json'):
    A=[a for a in adm(adm_,('name','name:en','name:ne')) if a[0]==7]; o=[]; T=[]
    for rx,en,la,lo in TOWNS:
        W=words(en); c=[a for a in A if a[2][0]<=la<=a[2][2] and a[2][1]<=lo<=a[2][3]]; m=[a for a in c if any(all(any(eq(x,w) for w in n) for x in W[:1]) for n in a[1])]
        T.append((rx,en,(m or [None])[0] and m[0][2])); 
        if not m: print('no outline',en,[a[3] for a in c])
    for pg,n,a,g,cf,ca in json.load(open(src,encoding='utf8')):
        t=next((t for t in T if re.search(t[0],a)),None) or next((t for t in T if re.search(t[0],n)),None); n=re.sub(r'(?<![A-Za-z])[A-Za-z]{1,4}(?![A-Za-z])|[०-९0-9]+(?=\s|$)',' ',n) if re.search('[\u0900-\u097f]',n) else n; n=re.sub(r'(होटेल|होटल|रेस्टुरेन्ट|रेष्टुरेन्ट|रिसोर्ट|एण्ड|एंड)',r' \1 ',n); n=re.sub(r'(प्रा\s*\.?\s*ल[िी]\s*\.?|प्रालि)',' ',n); n=re.sub(r'\s+',' ',n)
        o.append(dict(n=re.sub(r',?\s*(व्यास-|बन्दीपुर-|म्याग्दे-).*','',n).strip(' ,'),a=a,g=g,s='',box=t and t[2],ar=t and t[1],cf=cf))
    return o
DHK=(23.66,90.33,23.90,90.51); CTG=(22.22,91.74,22.43,91.90); SYL=(24.85,91.82,24.93,91.92)
def bangla(src='bd.json',adm_='bd_adm.json',pl='bd_pl.json'):
    R=json.load(open(src,encoding='utf8'))
    A=adm(adm_,('name','name:en','name:bn')); D=[a for a in A if a[0]==5]; U=[a for a in A if a[0]==6]; N=[a for a in A if a[0]==8]; o=[]
    SAD=ph('সদর'); P=[(9,{tuple(words(p['tags'][k])) for k in ('name','name:en','name:bn') if p['tags'].get(k)}-{()},circle(p['lat'],p['lon'],2.0 if p['tags']['place'] in('suburb','quarter','neighbourhood') else 4),p['tags'].get('name:en') or p['tags']['name']) for p in json.load(open(pl,encoding='utf8')) if 'lat' in p]
    DA=[('চট্টগ্রাম','Chittagong'),('চট্রগ্রাম','Chittagong'),('বগুড়া','Bogra'),('যশোর','Jessore'),('কুমিল্লা','Comilla'),('বরিশাল','Barisal'),("কক্স","Cox's Bazar")]
    seen={}
    for f,pg,di,nm,cf,la,no,g,sc in R:
        nm=re.sub(r"^['‘’\s]*(ঢার|টার)(?= )",'স্টার',nm).replace('হাটেল','হোটেল').replace('কাবার ','কাবাব ')
        if not g: continue
        n,a=split(la or nm); W=words(a+' '+di); 
        for k,v in DA:
            if k in a+di: W=W+words(v)
        d=find(words(di)+[w for k,v in DA if k in di for w in words(v)],D,(5,)) or find(W,D,(5,)); b=lv=nmz=None
        if d:
            m=(-.02+d[2][0],-.02+d[2][1],.02+d[2][2],.02+d[2][3]); Wd=[w for w in W if not any(eq(w,x) for n_ in d[1] for x in n_)]
            for L,l in ((P,9),(U,6),(N,8)):
                h=find(Wd,[x for x in L if big(x[2])<60],(l,),m)
                if h: b,lv,nmz=h[2],l,h[3]; break
            if not b and any(eq(w,SAD) for w in W): h=next((x for x in U if any(any(eq(w,SAD) for w in n_) and any(eq(w,y) for w in n_ for q in d[1] for y in q) for n_ in x[4]) and m[0]<=(x[2][0]+x[2][2])/2<=m[2] and m[1]<=(x[2][1]+x[2][3])/2<=m[3]),None); b,lv,nmz=(h[2],6,h[3]) if h else (None,None,None)
            if not b: b,lv,nmz=d[2],5,d[3]
        sn=int(''.join(str(ord(c)-0x9e6) if '০'<=c<='৯' else c for c in (sc or '0')) or 0); g='A+' if g=='A' and sn>=90 else g
        r=dict(fi={'bd_1.pdf':3,'bd_0.pdf':2,'bd_2.pdf':1}[f],n=n,a=a+' | '+di,g=g,s=sc and ''.join(str(ord(c)-0x9e6) if '০'<=c<='৯' else c for c in sc),box=b,ar=nmz,lv=lv,cf=cf,f={'bd_0.pdf':'2026-07-16','bd_1.pdf':'2026-07-16','bd_2.pdf':'2025-08-12'}[f]); o.append(r)
    return o

# --- Pakistan, Khyber Pakhtunkhwa: the public pages of https://lic.kpfsa.gov.pk/business-search saved as kp1.html .. kp5.html, five minutes apart (the site bans quick visitors); names are Latin
CARD=re.compile(r'(?s)<h5[^>]*>(.*?)</h5>\s*<p[^>]*>(.*?)</p>.*?<span class="text-xs font-bold">\s*([\d.]+)\s*</span>.*?bi-geo-alt"></i>(.*?)</span>.*?bi-building"></i>(.*?)</span>.*?Total Score</div>\s*<div[^>]*>\s*([\d.]+)')
def khyber():
    tx=lambda x:html.unescape(re.sub(r'\s+',' ',re.sub(r'<[^>]+>',' ',x))).strip(); R=[]
    for f in sorted(glob.glob('kp[1-9].html')):
        for c in open(f,encoding='utf8').read().replace('\\u0026','&').split('<div class="business-card">')[1:]:
            m=CARD.search(c); d=re.search(r'\b(\d{2}) ([A-Z][a-z]{2}) (\d{4})\b',c); q=re.search(r"showCriticalModal\(\s*'(\d+)',\s*'(?:[^'\\]|\\.)*',\s*'(\d*)'",c); b=re.search(r'rating-badge[^>]*>(.*?)</span>',c,re.S)
            if m and d: R.append([tx(m[k]) for k in range(1,7)]+['%s-%02d-%s'%(d[3],'JanFebMarAprMayJunJulAugSepOctNovDec'.index(d[2])//3+1,d[1]),q[2] if q else '',tx(b[1]) if b else ''])
    A=adm('kp_adm.json',('name','name:en')); AL={'DI Khan':'Dera Ismail Khan','Lower Chitral':'Lower Chitral','Malakand':'Malakand'}
    P=[(9,{tuple(words(p['tags'][k])) for k in ('name','name:en') if p['tags'].get(k)}-{()},circle(p['lat'],p['lon'],{'city':6,'town':5}.get(p['tags']['place'],3.5)),p['tags'].get('name:en') or p['tags']['name']) for p in json.load(open('kp_pl.json',encoding='utf8')) if 'lat' in p and p['tags']['place'] in ('city','town','village','suburb')]
    P=[x for x in P if any(size(n)>=3 for n in x[1]) and x[3] not in ('Bajara','Bazar')]+[(9,{('naran',)},circle(34.909,73.650,4),'Naran')]; o=[]
    for n,a,st,di,kind,sc,d,cr,lab in R:
        D=[x for x in A if x[0]==6 and x[3]==AL.get(di,di)+' District']; dw=words(di); W=[w for w in words(re.sub('(?i)nathiagali','nathia gali',re.sub('(?i)(dunga|donga|changla)gali',r'\1 gali',a))) if not any(eq(w,x) for x in dw)]; b=nm=None
        if D:
            m=(D[0][2][0]-.02,D[0][2][1]-.02,D[0][2][2]+.02,D[0][2][3]+.02); h=find(W,[x for x in P if size(max(x[1],key=len))>=3],(9,),m); town=find(dw,P,(9,),m)
            if h: b,nm=h[2],h[3]
            elif town and re.search('(?i)university road|saddar|city|ring road|g ?t road|hayatabad|main baza',a): b,nm=town[2],town[3]; b=(b[0]-.05,b[1]-.06,b[2]+.05,b[3]+.06)
            else: b,nm=D[0][2],D[0][3]
        o.append(dict(n=n,a=a+' | '+di,g=st.replace('.0',''),s=sc.replace('.0',''),box=b,ar=nm,lv=9,cf=99,f=d,x=lab))
    return o

# --- what is safe to show
LIM=15; NOPL='star house king new old city market road park grand green lake view hill river town village royal national international'.split()
def prep(R,OSM,places):
    """key words, kinds and whether the row may be used"""
    T=[(core(w,places),kinds(w),la,lo) for t,la,lo in OSM for w in [words(t)] if w]; ix=collections.defaultdict(list)
    for c,k,la,lo in T:
        for w in c[0]+c[1]: ix[cons(w)].append((c,k,la,lo))
    out=[]; drop=collections.Counter()
    for r in R:
        if re.search(r'(?i)\bbranch\W*\d',r['n']): drop['a numbered branch']+=1; continue
        W=words(r['n']); r['C']=core(W,places); r['Kd']=kinds(W)
        if not r['box']: drop['no area']+=1; continue
        if size(r['C'][0]+r['C'][1])<2: drop['no own name']+=1; continue
        if len(r['C'][0])==1 and inn(r['C'][0][0],WEAK,'weak'): drop['one everyday word']+=1; continue
        out.append(r)
    # the same name elsewhere: in the list or on the map
    jx=collections.defaultdict(list)
    for r in out:
        for w in r['C'][0]+r['C'][1]: jx[cons(w)].append(r)
    keep=[]
    for r in out:
        same={id(q):q for w in r['C'][0]+r['C'][1] for q in jx[cons(w)] if q is not r and agree(r['C'],r['Kd'],q['C'],q['Kd'])}.values()
        far=[q for q in same if (q['box']!=r['box'] or q['a']!=r['a'] or ('x' in r and q['g']!=r['g'])) and q['n']!='']
        o={id(x):x for w in r['C'][0]+r['C'][1] for x in ix[cons(w)] if agree(r['C'],r['Kd'],x[0],x[1])}
        r['same']=len(far); r['osm']=len(o); r['w']=big(r['box'])
        if any(q['box']==r['box'] and big(r['box'])<=10 and q.get('fi',0)>r.get('fi',0) and [cons(w) for w in q['C'][0]]==[cons(w) for w in r['C'][0]] for q in far): drop['older list']+=1; continue
        over=lambda q:q['box'][0]<=r['box'][2] and r['box'][0]<=q['box'][2] and q['box'][1]<=r['box'][3] and r['box'][1]<=q['box'][3]
        if any(over(q) and q['g']!=r['g'] and (re.sub(r'\W','',q['a'])!=re.sub(r'\W','',r['a']) or 'x' in r) and q.get('fi')==r.get('fi') for q in far): drop['two of the name in the area']+=1; continue
        b=r['box']; I=[x for x in o.values() if b[0]-.02<=x[2]<=b[2]+.02 and b[1]-.02<=x[3]<=b[3]+.02]
        if r['w']>5 and any(km(I[0][2],I[0][3],x[2],x[3])>.4 for x in I[1:]): drop['several of the name on the map']+=1; continue
        if r['w']>45 and len(far)+len(o)>4: drop['common name, whole district']+=1; continue
        if len(far)+len(o)>LIM*(1 if r['w']>10 else 3): drop['common name, wide area']+=1; continue
        if r['w']>45 and len(r['C'][0])<2: drop['one word, whole district']+=1; continue
        keep.append(r)
    return keep,drop
def run(c):
    R={'np':nepal,'bd':bangla,'kp':khyber}[c](); E=json.load(open(c+'_osm.json',encoding='utf8'))
    pl=[w for r in R if r['ar'] for w in words(r['ar'])]; pl=[w for w in dict.fromkeys(pl) if not inn(w,ADM,'adm') and size([w])>=2 and w not in {ph(x) for x in NOPL}]
    keep,drop=prep(R,[(e['tags'].get('name:en') or e['tags']['name'],(e.get('center') or e)['lat'],(e.get('center') or e)['lon']) for e in E],pl)
    L=[f"#place\t{' '.join(pl)}",f"#plain\t{' '.join(dict.fromkeys(PLAIN))}"]+[f"#{k}\t{' '.join(dict.fromkeys(v))}" for k,v in KIND.items()]; o=set()
    for r in keep: o.add('\t'.join((re.sub(r'\s+',' ',r['n']).strip(" '‘,.-"),' '.join(r['C'][0]),' '.join(r['C'][1]),''.join(sorted(r['Kd'])),' '.join('%.2f'%x for x in r['box']),r['g']+('/'+r['s'] if r['s'] else ''),r.get('f','2026-10-16'))))
    t='\n'.join(L+sorted(o))+'\n'
    with open(f'indic_{c}.tsv.gz','wb') as f:
        with gzip.GzipFile(fileobj=f,mode='wb',compresslevel=9,mtime=0) as z: z.write(t.encode())
    print(c,len(R),len(o),drop,os.path.getsize(f'indic_{c}.tsv.gz'))

# --- reading
def q(s):
    for srv in ('https://overpass-api.de/api/interpreter','https://overpass.private.coffee/api/interpreter','https://overpass.kumi.systems/api/interpreter')*2:
        try: r=requests.post(srv,data={'data':s},timeout=300,headers={'User-Agent':'food-hygiene-check/1.0'}); return r.json()['elements']
        except Exception as e: print(srv,str(e)[:80]); time.sleep(8)

def fetch(c):
    I={'bd':'BD','np':'NP'}[c]; A='[out:json][timeout:280];area["ISO3166-1"="'+I+'"][admin_level=2]->.a;'
    for f,x in (('osm','(nwr["amenity"~"^(restaurant|cafe|fast_food|bar)$"]["name"](area.a);'+('nwr["tourism"~"^(hotel|guest_house|motel|resort)$"]["name"](area.a);' if c=='np' else '')+');out center tags;'),
                ('pl','node["place"~"^(city|town|village|suburb|neighbourhood|quarter|municipality)$"]["name"](area.a);out tags center;'),
                ('adm','relation["boundary"="administrative"]["admin_level"~"^('+('6|7' if c=='np' else '5|6|7|8')+')$"](area.a);out tags bb;')):
        E=q(A+x); json.dump(E,open(f'{c}_{f}.json','w',encoding='utf8'),ensure_ascii=False); print(f,len(E)); time.sleep(8)

BN=re.compile('[\u0980-\u09ff]')
def page_bd(a):
    f,n=a; import fitz, tesserocr; from PIL import Image
    d=fitz.open(f); p=d[n]; api=tesserocr.PyTessBaseAPI(path='td/',lang='ben+eng',psm=tesserocr.PSM.SINGLE_BLOCK); o=[]
    for t in p.find_tables().tables:
        for r in t.rows:
            C=[c for c in r.cells if c]; 
            if len(C)<5: continue
            T=[p.get_text('text',clip=fitz.Rect(c)).strip().replace('\n',' ') for c in C]
            row=' '.join(T); m=re.search(r'BFSA\d{8,}',row)
            if not m: continue
            k=next(i for i,x in enumerate(T) if 'BFSA' in x or (i>1 and x.startswith('BFSA'))); 
            def ocr(c):
                pix=p.get_pixmap(dpi=300,clip=fitz.Rect(c)+(1.5,1.5,-1.5,-1.5)); api.SetImage(Image.open(io.BytesIO(pix.tobytes('png')))); return re.sub(r'\s+',' ',api.GetUTF8Text()).strip(),api.MeanTextConf()
            nm,cf=ocr(C[2]); di,_=ocr(C[1]); g=re.search(r'(?<![A-Z])(A\+|A|B|C|D)(?![a-z])',re.sub(r'BFSA\d+','',' '.join(T[3:]))); s=re.findall(r'(?<!\d)(\d{2,3})(?!\d)',re.sub(r'BFSA\d+','',' '.join(T[3:])))
            if not s: s=re.findall('[০-৯]{2,3}',' '.join(T[3:]))
            o.append([f,n,di,nm,cf,T[2] if not BN.search(T[2]) and not re.search('[\x00-\x1f]',T[2]) else '',m[0],g and g[1],s and s[-1]])
    return o
def page_np(n):
    import fitz, tesserocr; from PIL import Image
    d=fitz.open('np.pdf'); p=d[n]; api=tesserocr.PyTessBaseAPI(path='td/',lang='nep+eng',psm=tesserocr.PSM.SINGLE_BLOCK); o=[]
    for t in p.find_tables().tables:
        for r in t.rows:
            C=[c for c in r.cells if c]
            if len(C)<5: continue
            g=re.search(r'\(([ABCD])\)',p.get_text('text',clip=fitz.Rect(C[4])))
            if not g: continue
            def ocr(c):
                api.SetImage(Image.open(io.BytesIO(p.get_pixmap(dpi=300,clip=fitz.Rect(c)+(1.5,1.5,-1.5,-1.5)).tobytes('png')))); return re.sub(r'\s+',' ',api.GetUTF8Text()).strip(),api.MeanTextConf()
            nm,cf=ocr(C[1]); ad,ca=ocr(C[2]); o.append([n,nm,ad,g[1],cf,ca])
    return o


def read(c):
    import fitz
    J=[(f,n) for f in ('bd_0.pdf','bd_1.pdf','bd_2.pdf') for n in range(len(fitz.open(f)))] if c=='bd' else range(len(fitz.open('np.pdf')))
    with ProcessPoolExecutor() as ex: R=[r for x in ex.map(page_bd if c=='bd' else page_np,J) for r in x]
    json.dump(R,open(c+'.json','w',encoding='utf8'),ensure_ascii=False); print(len(R),'rows')


if __name__=='__main__':
    os.chdir(sys.argv[3]); {'read':read,'map':fetch,'table':run}[sys.argv[1]](sys.argv[2])
