"""Quebec: convictions of food establishments (MAPAQ and Ville de Montreal, last 24 months), for QuebecConvictionsSource (InspectionQuebec.kt).

Input: "Liste des condamnations" of https://www.donneesquebec.ca (dataset 515374ee-ce34-464f-9875-7d1af3fa9b2a, CC BY 4.0, updated daily).
Output: gzip TSV, one line per conviction: names (joined by "|"), house number, street, town, postal code, day of judgment, fine in dollars, offense code.
Usage: python build_bulk_qc.py listecondamnation.csv ../../core/src/main/resources/app/vela/core/inspect/bulk_qc.tsv.gz
"""
import csv, gzip, re, sys

NOT_FOOD = re.compile(r'ANIMA|CHIEN|CHAT|EQUIDE|LAITIERE|ELEVEUR|ESPECES|FERME|TRAINEAU')
CODES = [('INSALUBR', 'I'), ('TEMPERATURE EAU', 'W'), ('TEMPERATURE', 'T'), ('INSECTES', 'P'), ('BIJOUX', 'H'), ('BARBE', 'H'), ('BONNET', 'H'), ('LAVAGE DES MAINS', 'H'), ('PERSONNEL', 'H'), ('FUME', 'H'),
         ('PERMIS', 'L'), ('INSCRIPTION', 'L'), ('AMILISATION', 'E'), ('SURFACE', 'E'), ('LIEU OU VEHICULE', 'E'), ('LOCAL OU VEHICULE', 'E'), ('FORMATION', 'F'), ('IMPROPRE', 'U')]
# the operator is kept only with a word of a company or of the trade name: anything else may be a person, and no person's name belongs in the table
COMPANY = re.compile(r"\d|\b(CANADA|QU[EÉ]BEC|INC|LTD|LT[EÉ]E|LIMIT[EÉ]E|SENC|SEC|S\. ?E\. ?C|S\.E\.N\.C|ULC|CORP|CORPORATION|GROUPE|SOCI[EÉ]T[EÉ]|COMPAGNIE|COMPANIES|ENTREPRISES?|GESTION|FRANCHISES?|"
                     r"INDUSTRIES|SERVICES?|INVESTISSEMENTS?|PLACEMENTS?|DISTRIBUTIONS?|ALIMENTS?|ALIMENTATION|ALIMENTAIRES?|RESTOS?|RESTAURANTS?|RESTAURATION|CAF[EÉ]S?|COFFEE|BAR|BISTRO|BRASSERIE|PUB|"
                     r"PIZZA|PIZZERIA|SUSHI|GRILL|CUISINE|TRAITEUR|BUFFET|[EÉ]PICERIE|MARCH[EÉ]|SUPERMARCH[EÉ]|D[EÉ]PANNEUR|BOULANGERIE|P[AÂ]TISSERIE|BOUCHERIE|FROMAGERIE|H[OÔ]TEL|AUBERGE|CLUB|CENTRE)\b")


def words(n):
    return set(re.findall(r'[^\W\d_]{2,}', n.upper()))


def person(trade, operator):
    """'CHOUINARD DANIEL' beside 'DANIEL CHOUINARD', or no trade name at all"""
    return not COMPANY.search(operator.upper()) and not (words(operator) & words(trade) - {'DE', 'DU', 'LA', 'LE', 'LES', 'DES', 'ET', 'AU', 'AUX'} and len(words(operator)) != 2)


def day(s):
    m = re.match(r'(\d\d)/(\d\d)/(\d{4})', s)
    return '%s-%s-%s' % (m[3], m[1], m[2]) if m else ''


rows = []
for r in csv.DictReader(open(sys.argv[1], encoding='utf-8-sig', errors='replace')):
    if NOT_FOOD.search(r['Type_etablissement']) or NOT_FOOD.search(r['SOC_DESC_REGRP_TYP_ENTT']) or 'SPCA' in r['SOC_DESC_POURS']:
        continue
    names = []
    if words(r['Raison_sociale']) == words(r['Nom_exploitant']) and not COMPANY.search(r['Raison_sociale'].upper()):
        continue # a person trading under the own name
    for n in (r['Raison_sociale'], '' if person(r['Raison_sociale'], r['Nom_exploitant']) else r['Nom_exploitant']):
        n = re.sub(r'\s+', ' ', re.sub(r'\b(INC|LTEE|LTÉE|S\.E\.N\.C|SENC|ENR)\b\.?', '', n)).strip(' .,')
        if n and not re.match(r'^\d{4}[- ]\d{4}\b', n) and n not in names:
            names.append(n)
    a = re.sub(r'\s+', ' ', r['Adresse_lieu_infraction']).strip()
    m = re.match(r'^(?:[A-Z]?\d*[A-Z]?-)?(\d+)[A-Z]?\s*,?\s+(.*?),\s*\(QC\)\s*([A-Z]\d[A-Z])\s?(\d[A-Z]\d)', a)
    if not names or not m:
        continue
    code = next((c for w, c in CODES if w in r['SOC_NOM_ARTCL_INFRC']), '')
    fine = re.sub(r'[^\d]', '', r['Amende'].split(',')[0])
    rows.append('\t'.join(('|'.join(names), m[1], m[2], m[3] + m[4], day(r['Date_jugement']), fine, code)))
rows = sorted(set(rows))
with open(sys.argv[2], 'wb') as raw:
    with gzip.GzipFile(fileobj=raw, mode='wb', compresslevel=9, mtime=0) as z:
        z.write(('\n'.join(rows) + '\n').encode())
print(len(rows), 'convictions', len({tuple(r.split('\t')[1:4]) for r in rows}), 'addresses')
