-- Listings a geocoder put on a street instead of at their door. Read by tools/build-places-region.sh after the
-- duplicate pass, with `raw`, `corek` (id, lat, lng, ck = the core of the name) and `locs` in place.
--
-- 1. A row with a street name and NO house number is dropped when three or more rows with the same phone and
--    the same core name, all WITH house numbers and all inside one ~2 km cluster, sit 2 to 40 km away and none
--    of them has the row's postal code. A chain with one national phone never matches (its branches are not one
--    cluster). Every looser form tried on two states dropped real second branches.
-- 2. `dupaddr`: a street-only row whose name also has a numbered row in the region. The app draws it from z17.
CREATE MACRO hasnum(a) AS regexp_matches(
  regexp_replace(coalesce(a, ''), '(?i)\b(rt|rte|route|sr|state route|state rte|highway|hwy|i|county road|co rd|cr|[a-z]{2})[ .-]*[0-9]+[a-z]?\b', ' ', 'g'),
  '(^|[^A-Za-z0-9])[0-9]+[A-Za-z]?($|[^A-Za-z0-9])');
CREATE MACRO zip5(l) AS nullif(regexp_extract(coalesce(l, ''), '([0-9]{5})[^0-9]*$', 1), '');
CREATE TABLE stray_base AS
SELECT r.id, r.addr, k.lat, k.lng, k.ck, right(regexp_replace(coalesce(r.phone, ''), '[^0-9]', '', 'g'), 10) AS p,
  hasnum(r.addr) AS hn, zip5(x.loc) AS pz
FROM raw r JOIN corek k ON k.id = r.id LEFT JOIN (SELECT id, any_value(loc) AS loc FROM locs GROUP BY id) x ON x.id = r.id;
DELETE FROM stray_base WHERE length(p) < 7 OR p IN (SELECT p FROM stray_base GROUP BY p HAVING count(*) > 300);
CREATE TABLE stray_drop AS
SELECT u.id FROM stray_base u JOIN stray_base n ON n.p = u.p AND n.ck = u.ck AND n.id <> u.id
WHERE u.addr IS NOT NULL AND trim(u.addr) <> '' AND NOT u.hn AND u.pz IS NOT NULL AND n.hn AND n.pz IS NOT NULL
  AND abs(n.lat - u.lat) < 0.36 AND abs(n.lng - u.lng) < 0.5
  AND 111.32 * sqrt(pow(n.lat - u.lat, 2) + pow((n.lng - u.lng) * cos(radians(u.lat)), 2)) BETWEEN 2 AND 40
GROUP BY u.id
HAVING count(*) >= 3 AND count(*) FILTER (WHERE n.pz = u.pz) = 0
  AND max(n.lat) - min(n.lat) < 0.018 AND (max(n.lng) - min(n.lng)) * cos(radians(any_value(u.lat))) < 0.018;
DELETE FROM raw WHERE id IN (SELECT id FROM stray_drop);
SELECT (SELECT count(*) FROM stray_drop) AS stray_geocode_rows_dropped;
-- The flag; the row stays searchable and tappable.
CREATE TABLE dupaddr_b AS SELECT k.id, k.ck, hasnum(r.addr) AS hn FROM raw r JOIN corek k ON k.id = r.id WHERE r.addr IS NOT NULL AND trim(r.addr) <> '';
CREATE TABLE dupaddr AS SELECT id FROM dupaddr_b WHERE NOT hn AND ck IN (SELECT ck FROM dupaddr_b WHERE hn);
-- ...or a numbered row with the SAME phone that shares a name word of four letters or more ("Gray" and "Grey" spellings of one
-- business differ in the core key but not in the phone and the other words).
CREATE TABLE dupaddr_t AS SELECT k.id, unnest(string_split(k.ck, ' ')) AS tok FROM corek k;
DELETE FROM dupaddr_t WHERE length(tok) < 4;
CREATE TABLE dupaddr_p AS SELECT id, p FROM stray_base;
INSERT INTO dupaddr
SELECT DISTINCT u.id FROM dupaddr_p u JOIN stray_base ub ON ub.id = u.id AND NOT ub.hn AND ub.addr IS NOT NULL AND trim(ub.addr) <> ''
  JOIN dupaddr_p v ON v.p = u.p AND v.id <> u.id JOIN stray_base vb ON vb.id = v.id AND vb.hn
  JOIN dupaddr_t tu ON tu.id = u.id JOIN dupaddr_t tv ON tv.id = v.id AND tv.tok = tu.tok
WHERE u.id NOT IN (SELECT id FROM dupaddr);
SELECT (SELECT count(*) FROM dupaddr) AS dupaddr_rows_flagged;
