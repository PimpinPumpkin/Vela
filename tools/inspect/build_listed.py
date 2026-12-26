"""The lists of ListedSource (InspectionListed.kt): authorities' documents turned into small tables.

  python tools/inspect/build_listed.py ec <folder with the PDFs> listed_ec.tsv.gz    Ecuador: the PDFs linked on https://www.controlsanitario.gob.ec/calificate-con-arcsa/ (needs pymupdf)
  python tools/inspect/build_listed.py gu <folder with the PDFs> listed_gu.tsv.gz    Guam: "DEH Sanitation Inspection Results" on https://dphss.guam.gov/useful-dphss-info/reports (needs pymupdf)
  python tools/inspect/build_listed.py sby <folder with the CSVs> listed_sby.tsv.gz  Surabaya: https://ckan.surabaya.go.id/dataset/29152643-83a1-4a36-ba1b-c6330a055b1f

A row is name, town (the names a map gives it, joined by |), address without town and province, result code, date (yyyy-MM-dd or empty; the year then stands in the code: "A2024").
"""
import collections, glob, gzip, os, re, sys, unicodedata

import fitz

PV = ['AZUAY', 'BOLÍVAR', 'CAÑAR', 'CARCHI', 'CHIMBORAZO', 'COTOPAXI', 'EL ORO', 'ESMERALDAS', 'GALÁPAGOS', 'GUAYAS', 'IMBABURA', 'LOJA', 'LOS RÍOS', 'MANABÍ', 'MORONA SANTIAGO', 'NAPO', 'ORELLANA',
      'PASTAZA', 'PICHINCHA', 'SANTA ELENA', 'SANTO DOMINGO DE LOS TSÁCHILAS', 'SANTO DOMINGO', 'SUCUMBÍOS', 'TUNGURAHUA', 'ZAMORA CHINCHIPE']
f0=lambda s:''.join(c for c in unicodedata.normalize('NFD',s.upper()) if unicodedata.category(c)!='Mn')
PF={f0(p) for p in PV}
def lines(p,horiz):
    o=collections.defaultdict(list)
    for d in p.get_drawings():
        for it in d['items']:
            if it[0]=='l': a,b=it[1],it[2]; r=fitz.Rect(min(a.x,b.x),min(a.y,b.y),max(a.x,b.x),max(a.y,b.y))
            elif it[0]=='re': r=it[1]
            else: continue
            if horiz:
                if r.width>8:
                    for y in ({round(r.y0),round(r.y1)} if r.height>3 else {round((r.y0+r.y1)/2)}): o[y].append((r.x0,r.x1))
            elif r.height>5:
                for x in ({round(r.x0),round(r.x1)} if r.width>3 else {round((r.x0+r.x1)/2)}): o[x].append((r.y0,r.y1))
    return o
def cov(L):
    L=sorted(L); t=0; e=-1e9
    for a,b in L:
        if b>e: t+=b-max(a,e); e=b
    return t
def merge(v,d=4):
    o=[]
    for x in sorted(v):
        if o and x-o[-1]<=d: continue
        o.append(x)
    return o


# the towns as the lists write them -> where they lie, for a place whose address gives no street and perhaps no town
EC_AT={'Santa Cruz|Puerto Ayora':'-0.747 -90.313','Ambato':'-1.242 -78.629','Mejía|Machachi':'-0.512 -78.566','Cuenca':'-2.897 -79.004','Machala':'-3.259 -79.959','Ibarra':'0.352 -78.12','Riobamba':'-1.673 -78.648',
 'Portoviejo':'-1.053 -80.453','Manta':'-0.949 -80.719','Guaranda':'-1.592 -79.002','Cayambe':'0.041 -78.143','Rumiñahui|Sangolquí':'-0.329 -78.448','Loja':'-3.997 -79.202','Bahía de Caráquez':'-0.6 -80.424','Babahoyo':'-1.801 -79.534',
 'Daule|La Aurora':'-1.864 -79.98','Playas':'-2.636 -80.391','Quito':'-0.22 -78.512','Jipijapa':'-1.348 -80.579','Catamayo':'-3.987 -79.357','Puyo':'-1.485 -77.997','Piñas':'-3.681 -79.683','Santa Elena|Montañita|Olón|Manglaralto|Ballenita':'-2.227 -80.858',
 'Arenillas':'-3.558 -80.07','Chone':'-0.699 -80.094','Latacunga':'-0.934 -78.615','Quevedo':'-1.024 -79.466','Naranjal':'-2.674 -79.617','La Libertad':'-2.221 -80.909','Paján':'-1.557 -80.428','Santa Rosa':'-3.45 -79.96','Tena':'-0.992 -77.816',
 'San Miguel':'-1.708 -79.042','Santo Domingo':'-0.253 -79.175','Orellana|El Coca':'-0.466 -76.987','Pelileo':'-1.33 -78.544','Montecristi':'-1.047 -80.659','Pedro Vicente Maldonado':'0.086 -79.052'}
EC_TOWN={'LOA':'Loja','DOMINGO':'Santo Domingo','SANTO DOMINGO SANTO':'Santo Domingo','AMBATO AMBATO':'Ambato','SAN PEDRO DE PELILEO':'Pelileo','MONTECRIST I':'Montecristi'}


def joiner(texts):
    """a narrow cell breaks a word at its end ("ESMER ALDAS"): two pieces are one word when the whole one stands elsewhere in the lists and one piece never stands alone there more than twice"""
    n=collections.Counter(w for t in texts for w in re.findall(r'[A-ZÑÁÉÍÓÚÜ]+',t.upper()))
    def fix(t):
        w=t.split(' '); k=0
        while k+1<len(w):
            a,b=w[k].upper(),w[k+1].upper()
            if re.fullmatch('[A-ZÑÁÉÍÓÚÜ]+',a) and re.fullmatch('[A-ZÑÁÉÍÓÚÜ]+',b) and len(a+b)>=6 and n[a+b]>=2 and min(n[a],n[b])<=2: w[k:k+2]=[w[k]+w[k+1]]
            else: k+=1
        return ' '.join(w)
    return fix


def tidy(n):
    """one reading of a listed name: apostrophes and their stray blanks, pieces of a broken word, company endings"""
    n=re.sub('[“”"]',' ',n); n=re.sub('[´`’‘]',"'",n); n=re.sub(r"\s*'\s*(?=S\b)","'",n); n=re.sub(r'(?i)\bMC DONALD','MCDONALD',n)
    n=re.sub(r'(?<=[A-ZÑ]{5}) (?=(R|RÍA|AS|TE|RO)\b)','',n); n=re.sub(r'(?<=[A-ZÑ]{6}) (?=[STLN]\b(?!\.))','',n)
    n=re.sub(r'(?i)\bS\.\s?A\.?(\s?S\.?)?(?=[\s)–-]|$)|\bC[IÍ]A\.? ?LTDA\.?|\bC\.L\.|\bCORP\.','',n)
    n=re.sub(r'(BATAN SHOPPING|MALL DEL RÍO|MIRAFLORES)\s.*',r'\1',n) # the next row's first words
    return re.sub(r'\s+',' ',n).strip(' .-–\'"“”') if re.search(r"[A-Za-zÑñ]{3}",n) else ''


def ecuador(folder, target):
    OUT=[]
    for f in sorted(glob.glob(os.path.join(folder, '*.pdf'))):
        d=fitz.open(f); n=0
        for p in d:
            H=lines(p,1); V=lines(p,0)
            if not H or not V: continue
            w=max(cov(L) for L in H.values()); Y=merge([y for y,L in H.items() if cov(L)>.75*w]); h=max(cov(L) for L in V.values()); X=merge([x for x,L in V.items() if cov(L)>.5*h],6)
            W=p.get_text('words')
            for y0,y1 in zip(Y,Y[1:]):
                c=[' '.join(w[4] for w in sorted((w for w in W if y0<=(w[1]+w[3])/2<y1 and x0<=(w[0]+w[2])/2<x1),key=lambda w:(w[5],w[6],w[7]))) for x0,x1 in zip(X,X[1:])]
                if any(c): OUT.append([f,p.number]+c); n+=1
        print(f,n)
    M=[]
    for r in OUT:
        c=[re.sub(r'\s+',' ',x).strip() for x in r[2:]]
        if any('Nombre del' in x or 'Nro' in x for x in c): continue
        if any(f0(x) in PF for x in c): M.append([r[0],r[1],c])
        elif M and M[-1][0]==r[0] and len(M[-1][2])==len(c): M[-1][2]=[(a+' '+b).strip() for a,b in zip(M[-1][2],c)]
        elif M and M[-1][0]==r[0]:
            q=M[-1][2]; k=len(c)-1
            t=[x for x in c if x]; 
            if len(t)==1: j=max(range(len(q)),key=lambda j:len(q[j]) if j>len(q)//2 else 0); q[j]=(q[j]+' '+t[0]).strip()
    S=[]
    for f,pn,c in M:
        i=next((k for k,x in enumerate(c) if f0(x) in PF or any(f0(x).startswith(z+' ') for z in PF)),None)
        if i is None: continue
        t=[x for x in c[:i] if x and not re.fullmatch(r'[\d.\s-]*',x) and not re.search(r'ARCSA|PF-EPF|^\d{9,}',x) and x.upper() not in('NO TIENE','NO APLICA')]; a=c[i+1:]; ct=a[0] if a else ''; rest=a[1:]; k=next((j for j,x in enumerate(rest) if re.fullmatch(r'"?[ABC]"?',x)),None)
        if k is None: continue
        ad=' '.join(x for x in rest[:k] if x); dt=' '.join(rest[k+1:]).strip(); m=re.search(r'(\d{1,2})\s*[/-]\s*(\d{1,2})\s*[/-]\s*(\d{4})',dt); y=re.search(r'20\d\d',dt)
        S.append(dict(n=t[0] if t else '',prov=c[i],town=ct,a=ad,g=rest[k].strip('"'),d='%s-%02d-%02d'%(m[3],int(m[2]),int(m[1])) if m else (y[0] if y else ''),f=f))
    S=[x for x in S if x['n']]
    AL={'DAULE':'Daule|La Aurora','RUMIÑAHUI':'Rumiñahui|Sangolquí','SANTA CRUZ':'Santa Cruz|Puerto Ayora','MEJIA':'Mejía|Machachi','MEJÍA':'Mejía|Machachi','SANTA ELENA':'Santa Elena|Montañita|Olón|Manglaralto|Ballenita','ORELLANA':'Orellana|El Coca','PUERTO FRANCISCO DE ORELLANA':'Orellana|El Coca','PASTAZA':'Pastaza|Puyo','SUCRE':'Bahía de Caráquez','DURÁN':'Durán|Eloy Alfaro','SANTO DOMINGO':'Santo Domingo'}
    o=[]; drop=collections.Counter(); fix=joiner([x[k] for x in S for k in ('n','a','town','prov')])
    for x in S:
        t=x['town'].strip(); a=fix(x['a'])
        if not t:
            m=re.search(r'(SANTO DOMINGO|MANTA|PORTOVIEJO|MONTECRISTI|JIPIJAPA|CUENCA|LOJA|MACHALA|AMBATO|RIOBAMBA)',a); t=m[1] if m else ''
        if not t: drop['no town']+=1; continue
        for w in sorted({x['prov'],t},key=lambda w:(-len(w),w)): a=re.sub(r'(?i)(?<!\w)'+re.escape(w)+r'(?!\w)',' ',a)
        a=re.sub(r'(?i)DE LOS TS[AÁ]CHILAS',' ',a)
        a=re.sub(r'\s+',' ',a).strip(' /,-'); n=tidy(fix(x['n'])); d=x['d'] if len(x['d'])==10 else ''; g=x['g']+('' if d else x['d'])
        if not n: drop['no name']+=1; continue
        if len(a)<4: drop['no street']+=1; continue
        t=EC_TOWN.get(t.upper()) or AL.get(t.upper(),t.title())
        if t not in EC_AT: print('no position for',t)
        o.append('\t'.join((n,t,a,g,d,EC_AT.get(t,''))))
    o=sorted(set(o))

    save(o, target, drop)


def save(o, target, drop):
    with open(target, 'wb') as raw:
        with gzip.GzipFile(fileobj=raw, mode='wb', compresslevel=9, mtime=0) as z:
            z.write(('\n'.join(o) + '\n').encode())
    print(len(o), 'rows', dict(drop), os.path.getsize(target), 'bytes')


GUAM_AT={'Tumon|Tamuning':'13.505 144.795 4','Tamuning':'13.488 144.781 4','Dededo':'13.518 144.839 5','Anigua|Hagatna|Agana':'13.474 144.750 3'} # where and how far around, in km
GUAM={'Tumon':'Tumon|Tamuning','Agana':'Hagatna|Agana','Anigua':'Anigua|Hagatna|Agana','Upper Tumon':'Tumon|Tamuning'}


def guam(folder, target):
    """name - village, kind, date, type of inspection, demerits, grade; a visit without a grade (an assessment after a storm, a festival stall) is no result"""
    o=set(); drop=collections.Counter()
    for f in glob.glob(os.path.join(folder,'*.pdf')):
        for p in fitz.open(f):
            for t in p.find_tables().tables:
                for r in t.extract():
                    c=[re.sub(r'\s+',' ',x or '').strip() for x in r]
                    if len(c)<7 or not c[0].isdigit(): continue
                    m=re.search(r'(\d+)/(\d+)/(\d{4})',c[3])
                    if not m or not re.search('(?i)restaurant|cafe|coffee|bakery|fountain|catering|bar',c[2]) or re.search('(?i)school|elem',c[1]): drop['no eatery']+=1; continue
                    g='S' if 'Susp' in c[6] else c[6] if c[6] in 'ABCD' and c[6] else ''
                    if not g: drop['no grade']+=1; continue
                    x=re.match(r'(.*?)(?:\s*\(Inside ([^)]*)\))?\s*-?\s+(Upper Tumon|Tumon|Tamuning|Dededo|Yigo|Agana|Anigua|Mangilao|Barrigada|Agat|Sinajana|Hagatna|Piti|Yona|Santa Rita|Merizo|Inarajan|Talofofo|Asan|Harmon|Mongmong|Maite|Toto|Chalan Pago|Ordot|Umatac)$',c[1])
                    if not x: drop['no village: '+c[1]]+=1; continue
                    n=re.sub(r'(.*) \(The\)$',r'The \1',x[1].strip(' -')); n=re.sub(' (Tamuning|Tumon)$','',n)
                    if n in ('Subway',): drop['more than one there']+=1; continue
                    v=GUAM.get(x[3],x[3]); o.add('\t'.join((n,v,'',g+('/'+c[5] if c[5].isdigit() else ''),f'{m[3]}-{int(m[1]):02d}-{int(m[2]):02d}',GUAM_AT.get(v,''))))
    save(sorted(o),target,drop)


def surabaya(folder, target):
    """the health office's monthly lists of places that meet the rules; each month repeats the year so far, so a place keeps its first spelling"""
    import csv
    o={}; drop=collections.Counter()
    for f in sorted(glob.glob(os.path.join(folder,'*.csv'))):
        for r in csv.reader(open(f,encoding='utf8',errors='replace'),delimiter=';'):
            if len(r)<8 or r[4].strip()!='restoran' or r[7].strip()!='Ya': drop['no restaurant']+=1; continue
            n=re.sub(r'\s+',' ',r[0]).strip(); a=re.sub(r'\s+',' ',r[1]).strip(); n=re.sub(r'(?i)^mc ?donald\W?s','McDonald\'s',n)
            if re.match(r'(CV|PT)\b',n): drop['a company']+=1; continue
            o['\t'.join((n,'Surabaya',a,'Y','','-7.27 112.73 15'))]=1
    save(sorted(o),target,drop)


if __name__ == '__main__':
    {'ec': ecuador, 'gu': guam, 'sby': surabaya}[sys.argv[1]](sys.argv[2], sys.argv[3])
