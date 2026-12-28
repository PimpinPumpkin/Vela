package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface

/**
 * Road number badges as a table and a drawing: country and road to form ([RULES]), form to outline ([SHAPES]), color
 * letter to the four colors of day, night and drive ([INKS]).
 *
 * The outlines are Vela's own drawings. Their sizes, their colors and which road wears which were measured on Google's maps.
 * An outline is the edge of the FILL; the inner and the outer line are 1 dp each around it, the number is 9.2 dp medium.
 * A new form is a row here and nothing else.
 */
internal object RoadBadges {
    /** What a road wears: [form] is "shape.color", [text] the number as its badge writes it. */
    data class Badge(val form: String, val text: String)

    /** The look of the map a badge stands on. */
    enum class Look { DAY, NIGHT, DRIVE_NIGHT }

    /**
     * Country (or country-part, as in the tile's `route_1_network`) and its rules, first match wins: `key=form`.
     * Key: letters = the ref's own prefix ("A" for "A12"); digits and `x` = that very number ("5xx"); `#2` = a bare number of two
     * digits; `0` = any bare number; `:word` = a part of the network tag; `*` = the rest. `m`, `t`, `p`, `s` before `0`, `*` or `#`
     * ask for a motorway, trunk, primary, secondary road. `BR>` drops the prefix from the text, `RN>N` writes another one.
     * From the country's own signs, with no map to compare: AM, BY P, DK O, FI, FR D and M, GR A, HK, IL's colors but green, JP prefectures,
     * KR but the expressway, MT main roads, NC, PT IP, RO, TW, and every road of a country without a row.
     */
    private const val RULES = """
AD CG1=r CG2=r CG3=r CG=b N=r C=g
AE E=chev.n *=G
AL A=oct.g *=w
AM M=b H=w
AO *=G
AR RN>=chev.w RP>=g m0=g 0=chev.w *=g
AT A=b S=b B=b L=y
AU :NR=chev.w 1=chev.w 94=chev.w 95=chev.w 0=esc.b *=G
AU-VIC M=chev.G 0=esc.b *=G
AU-SA M=chev.G 0=chev.G *=G
AU-NT 0=chev.G *=G
AU-QLD :S=esc.b #1=chev.w 1x=chev.w 0=esc.b *=G
AZ M=b
BA E=g *=b
BD N=g R=y Z=y
BE A=w R=w N=b
BG A=g 0=b
BN 0=b
BO F>=us.g 0=us.g
BR BR>=chev.w 0=chev.w *=w
BW *=G
BY M=r P=r *=w
CA TCH>=leaf.L 0=chev.w *=w
CA-AB :secondary=round.w 5xx=round.w 6xx=round.w 7xx=round.w 8xx=round.w *=chev.w
CA-ON 4xx=chev.w :primary=chev.w :secondary=trap.w *=trap.w
CA-MB :Winnipeg=trap.w 1xx=chev.w #3=round.w *=chev.w
CA-SK 6xx=w 7xx=w *=chev.b
CA-QC :A=chev.b :R=chev.g A>=chev.b *=chev.g
CA-NB #1=g #2=g 1xx=b *=w
CA-NL *=w
CA-YT *=w
CA-NT *=g
CA-NS :H=chev.b 1xx=chev.b #3=br *=us.w
CD *=b
CH m0=hex.r A>=hex.r 0=b H=b
CI *=G
CL *=us.w
CM N=r *=y
CN Gxxx=r G=cn.g Sxxx=y S=cns.g X=w Y=w
CO *=us.w
CR *=round.w
CU A=oct.g *=w
CY A=hex.G B=b *=w
CZ D>=r m0=r *=b
DE m0=hexw.b A>=hexw.b B>=y t0=y *=w
DJ RN=r
DK E=g #2=y #1=y *=w
DO *=do.b
DZ RN>N=r A=r N=r CW>W=y W=y
EC E35=int.b :primaria=int.b E>=int.g
EE E=g #1=r 10=r 11=r #2=y *=w
EG 0=w
ES E=g AP=b R=b N=r m*=b t*=o p*=o s*=g *=y
ET *=y
FI E=g #1=r 1x=r 2x=r #2=y *=w
FR A=r N=r M=b E=g D=y *=w
GB M=b mA=b A=G *=w
GE E=g *=b
GH *=b
GR EO>=b A>=oct.g E=g *=b
GT CA=us.w *=us.w
HK 0=esc.y
HN *=w
HR A=hex.g E=g D=b *=y
HT RN>=chev.w *=chev.w
HU M=chev.b E=g *=g
ID 0=id.k *=w
IE M=b N=G *=w
IL m0=il.b #1=il.r #2=il.r #3=il.l *=il.m
IN NH>=chev.y NE=chev.y SH>=insh.w *=w
IQ M>=hex.b m*=hex.b *=g
IR m0=b #1=b #2=g *=w
IS *=w
IT A=oct.g RA=oct.g E=g S=b *=b
JM T=b A=g *=w
JO 15=G 25=G 35=G 65=G 20=G *=w
JP E=g :national=tri.b m*=half.g #1=tri.b #2=tri.b *=side.b
KE C=g *=G
KG *=b
KH *=us.w
KR m0=crown.q :national=round.q :expressway=id.k *=y
KW *=w
KZ *=b
LA #4=th.w *=b
LB M>=w *=w
LK E=b *=g
LT E=g A=r #3=y *=w
LU A=b N=r E=g *=y
LV E=g A=r P=b *=w
MA A=b RN>N=r N=r RR>R=r R=r RP>P=y P=y
MD E=g M=us.r R=chev.b L=chev.y
ME E=g M=b *=y
MG *=r
MK E=g A=g *=y
ML *=r
MN *=y
MR RN>N=w *=w
MT #1=g *=y
MU *=G
MW *=G
MX MEX>=mx.w RADIAL>=chev.w *=w
MY AH=b *=hex.y
MZ *=G
NA *=G
NG P=y *=G
NI *=us.w
NL A=r S=b *=y
NO E=g t0=g p0=g *=w
NP F=w *=g
NZ SH>=esc.r m0=esc.r t0=esc.r *=w
OM N>=b *=b
PA 0=chev.w *=w
PE PE>=crown.k *=w
PH E=chev.y N>=w *=w
PK M=half.g L=half.g N=side.b *=w
PL A=r S=r E=g #1=r #2=r *=y
PR PR>=round.w *=round.w
PT A=b E=g *=w
PY PY>=chev.w *=chev.w
QA *=w
RO DN>=r DJ>=b DC>=y A=g E=g *=r
RS A=g E=g #3=y *=b
RU mM=g *=b
RW *=G
SA m0=w #3=dome.L #4=round.w 80=w 40=w 0=ksa.L *=w
SE E=g *=b
SG *=hex.y
SI A=g H=g E=g *=y
SK D=r R=r E=g *=b
SN *=r
SV *=us.w
SY M=r *=w
TH m0=th.g *=th.w
TJ *=b
TM M=b *=w
TN RN>P=r A=r P=r *=g
TR O=hex.o E=g *=b
TW m0=flower.f :expressway=tri.r 6x=tri.r 7x=tri.r 8x=tri.r #1=tri.b #2=tri.b *=w
UA E=g *=b
UG *=y
UY *=chev.g
UZ *=b
VE *=chev.w
VN CT=y QL=b AH=b *=w
ZA N>=pent.n m0=pent.n *=G
ZM *=G
ZW *=G
"""

    /** Neighbors and territories whose signs are another row's. */
    private val SAME = mapOf("PS" to "IL", "RE" to "FR", "GP" to "FR", "MQ" to "FR", "GF" to "FR", "YT" to "FR", "MC" to "FR", "SM" to "IT",
        "IM" to "GB", "JE" to "GB", "GG" to "GB", "LI" to "CH", "MO" to "CN", "CK" to "NZ", "GU" to "US", "VI" to "US", "LS" to "ZA", "SZ" to "ZA")

    private val rules: Map<String, List<Pair<String, String>>> by lazy {
        RULES.trim().lines().associate { l -> l.substringBefore(' ') to l.substringAfter(' ').split(' ').map { it.substringBefore('=') to it.substringAfter('=') } }
    }

    /** Cyrillic and Greek letters of a ref that look like Latin ones, written in Latin. */
    private const val ALIKE = "АAВBЕEКKМMНHОOРPСCТTХXПPΑAΒBΕEΟOՄMՀH"

    private fun latin(s: String) = s.map { if (it in 'a'..'z') it.uppercaseChar() else it }.map { c -> ALIKE.indexOf(c).let { if (it >= 0 && it % 2 == 0) ALIKE[it + 1] else c } }.joinToString("")

    /**
     * The badge of a road from its tile tags, or null for none. [country] is where the map stands; a `route_1_network` that names a
     * country ("FR:A-road") wins over it, which settles a road just across a border. A ref of several numbers wears the first.
     */
    fun of(country: String, network: String?, cls: String?, routeNet: String?, ref: String?, drive: Boolean = false): Badge? {
        val first = ref.orEmpty().split(';').firstOrNull { it.isNotBlank() }?.trim() ?: return null
        val parts = routeNet.orEmpty().split(':')
        val named = if (routeNet?.startsWith("US:PR") == true) "PR" else parts[0].takeIf { it == "US" || it in rules && (parts.size > 1 || it == "BR") }
        val iso = named ?: when { network?.startsWith("us-") == true -> "US"; network?.startsWith("gb-") == true -> "GB"
            network?.startsWith("ie-") == true -> "IE"; network?.startsWith("ca-") == true -> "CA"; else -> SAME[country] ?: country }
        if (network == "ca-transcanada") return Badge("leaf.L", first.filter(Char::isDigit))
        // The Russian and Kazakh "Р" is an R, the Ukrainian one a P; a Czech "I/7" is a 7.
        var raw = latin(if (iso == "RU" || iso == "KZ") first.replace('Р', 'R') else first)
        if (iso == "CZ" || iso == "SK") raw = raw.substringAfterLast('/')
        if (iso == "US") return us(network, raw, drive)
        val compact = raw.filter { it != ' ' && it != '.' }
        val letters = compact.takeWhile { !it.isDigit() }.trimEnd('-')
        val digits = compact.dropWhile { !it.isDigit() }
        val mark = when (cls?.substringBefore('_')) { "motorway" -> 'm'; "trunk" -> 't'; "primary" -> 'p'; "secondary" -> 's'; else -> ' ' }
        val count = digits.takeWhile(Char::isDigit).length
        val bare = compact.replace("-", "")
        val text = if (iso in DASHED || iso + letters in DASHED) compact else bare
        val tags = parts.drop(1)
        val own = listOfNotNull(rules["$iso-${parts.getOrNull(1)}"], rules[iso]).flatten()
        for ((key, form) in own) {
            var k = key
            if (k[0].isLowerCase() && k[0] != 'x') { if (k[0] != mark) continue; k = k.drop(1) }
            val prefix = k.substringBefore('>')
            val hit = when {
                k == "*" -> true
                k[0] == ':' -> tags.any { it == k.drop(1) }
                k[0] == '#' -> letters.isEmpty() && count == k[1].digitToInt()
                k == "0" -> letters.isEmpty()
                k.any { it.isDigit() || it == 'x' } -> bare.length == k.length && bare.indices.all { k[it] == bare[it] || k[it] == 'x' && bare[it].isDigit() }
                else -> letters == prefix
            }
            if (hit) return Badge(form, if (k.contains('>')) k.substringAfter('>') + digits else text)
        }
        return if (compact.length > 9) null else Badge(if (letters == "E") "rect.g" else if (letters == "AH" || mark == 'm') "rect.b" else "rect.w", text)
    }

    /** The United States by the tile's own classes: every state route wears the circle, a county road ("CR E6") a white square and none in a drive. */
    private fun us(network: String?, ref: String, drive: Boolean): Badge? {
        val number = ref.replace(US_PREFIX, "").replace(" ", "")
        return when {
            ref.startsWith("CR ") -> if (drive) null else Badge("rect.w", number)
            network == "us-interstate" && !ref.startsWith("AK") -> Badge("int.b", number)
            network == "us-highway" -> Badge("us.w", number)
            network != null && network.startsWith("us-") -> Badge("round.w", number)
            else -> Badge("rect.w", number)
        }
    }

    private val US_PREFIX = Regex("^(I|US|SR|SH|CR|[A-Z]{2})[ -](?=[A-Z]?\\d)")
    /** Where the badge keeps the dash of "M-9" and "B-20", a country or a country and its prefix; the others write "M03". */
    private val DASHED = setOf("ES", "BY", "RU", "KZ", "AD", "BR", "KG", "GI", "PKM", "PKL", "TRO")

    /** The lowest tile zoom at which a road has its badge. */
    fun minZoom(network: String?, cls: String?, ref: String?): Int = when {
        ref?.startsWith("CR ") == true -> 14
        cls?.startsWith("motorway") == true || network == "us-interstate" -> 8
        network?.startsWith("us-") == true || network?.startsWith("ca-") == true || cls == "trunk" || cls == "primary" -> 9
        cls == "secondary" -> 10
        else -> 12
    }

    /** One outline: the right half of the FILL from the top center to the bottom center in dp ([half] its widest x), its least width,
     *  width = [k] x text width + [c], and the number's baseline [ty]. [band] and [bar] end the colored top and the line under it. */
    private class Shape(val path: String, val half: Float, val min: Float, val k: Float, val c: Float, val ty: Float,
        val band: Float = 0f, val bar: Float = 0f, val miter: Boolean = false, val plate: String? = null)

    private const val CHEV = "0,0 L6.2,0 Q7.1,0 7.1,1.1 L7.1,11.1 Q7.1,12.3 5.6,12.8 L0,14.8"
    private const val HEX = "0,0 L6,2.5 Q7.1,3 7.1,4.1 L7.1,10.1 Q7.1,11.1 6.2,11.9 L0,14.6"
    private const val US = "0,0.1 Q4.2,1.8 6.7,0 L7.9,1.8 C5.3,5.6 8.4,7.2 8.3,9.9 C7.8,13.9 7.4,14.5 1.9,14.4 L0,15.1"
    private const val HEX_FLAT = "0,0 L5.1,0 L7.3,7.4 L5.1,14.8 L0,14.8"
    private const val LEAF = "0,.7 L1.6,2.7 L2.4,2.4 L2.9,2.6 L2.6,4.2 L3.4,5.4 L4.5,5.6 L6.1,5.1 L7.1,5.1 L7.4,5.5 L7.1,6.3 L7.2,8.4 L6,9.9 L7.1,10.3 L7.1,10.6 L5.1,12.7 L6.4,13.9 L6.5,14.6 L4,15.4 L1.8,15.4 L.5,15 L.5,17.4 L0,17.7"
    private const val IL = "0,1 L8,2.2 L10.3,5.3 L10.9,7.5 L10.3,9.7 L8,12.8 L0,14"
    private const val DOME = "0,1.4 C3.6,1.4 5.8,3.4 6,5.6 L8.4,5.9 Q9.1,6 9.1,6.7 L9.1,16.1 Q9.1,16.8 8.4,16.8 L0,16.8"

    private fun box(w: Float, h: Float, r: Float) = "0,0 L${w - r},0 Q$w,0 $w,$r L$w,${h - r} Q$w,$h ${w - r},$h L0,$h"

    private val SHAPES: Map<String, Shape> = mapOf(
        "rect" to Shape(box(5.2f, 13f, 2f), 5.2f, 10.4f, .95f, 2.9f, 9.45f),
        "round" to Shape("0,0 L.4,0 C3.7,0 6.4,2.7 6.4,6 L6.4,8.9 C6.4,12.2 3.7,14.9 .4,14.9 L0,14.9", 6.4f, 12.8f, .92f, 1.5f, 10.25f),
        "chev" to Shape(CHEV, 7.1f, 12f, .92f, 3.8f, 9.35f),
        "do" to Shape("0,0 L6.2,0 Q6.8,0 6.6,.9 L6,3 L6,15 L0,17.4", 6.6f, 13.2f, 1f, 5f, 12.3f, band = 2.9f),
        "hex" to Shape(HEX, 7.1f, 14.9f, 1f, 6.4f, 10.2f),
        "hexw" to Shape(HEX, 7.1f, 20.7f, 1f, 6.4f, 10.2f),
        "oct" to Shape("0,0 L5.1,1.9 L6.8,7.2 L5.1,12.5 L0,14.4", 6.8f, 13.6f, .9f, 5f, 10.1f),
        "pent" to Shape("0,0 L8.9,6 Q9.5,6.4 9.3,7.1 L6.8,14.9 Q6.5,15.6 5.8,15.6 L0,15.6", 9.4f, 18.8f, 1f, 8f, 12.1f),
        "esc" to Shape("0,0 L5.6,0 Q6.5,0 6.5,1.1 L6.5,7.7 C6.6,11.9 4.4,15 0,15.6", 6.5f, 11.4f, .6f, 9f, 10.1f),
        "half" to Shape("0,0 L6.5,0 Q7.15,0 7.15,.7 L7.15,7.2 C7.4,11.8 4.7,15.1 0,15.1", 7.15f, 14.3f, 1f, 4.6f, 9.3f),
        "trap" to Shape("0,0 L6.1,0 Q7.5,.2 7.3,1.6 L6,11.5 Q5.8,12.7 4.8,12.8 L0,12.8", 7.3f, 13.1f, .9f, 4.1f, 9.3f),
        "us" to Shape(US, 8.3f, 13.6f, .9f, 3.5f, 10.4f),
        "insh" to Shape(US, 8.3f, 13.6f, .9f, 3.5f, 11.5f, band = 3.8f),
        "crown" to Shape(US, 8.3f, 13.6f, .9f, 3.5f, 11.5f, band = 3.8f),
        "int" to Shape("0,0 Q3.1,2.1 6.5,.1 C7.4,1.4 8,3.1 8,5.6 C8,11.3 6,16.1 0,17.7", 8f, 16f, .95f, 3.6f, 12.4f, band = 3.2f, bar = 4.55f, miter = true),
        "mx" to Shape("0,1 Q3.6,1.6 5.8,0 L7.6,1.7 C6.3,4.3 7.2,6 7.2,8 C7.2,11.4 3.6,12.6 0,14.4", 7.6f, 15.2f, .9f, 4.6f, 9.6f),
        "cn" to Shape(box(9.9f, 18.1f, 2f), 9.9f, 19.8f, .95f, 7f, 13.6f, band = 3.7f),
        "cns" to Shape(box(9.9f, 18.1f, 2f), 9.9f, 19.8f, .95f, 7f, 13.6f, band = 3.7f),
        "id" to Shape(HEX_FLAT, 7.3f, 14.6f, 1f, 7f, 11.8f, band = 2.8f),
        "leaf" to Shape(box(9.4f, 18.8f, 2f), 9.4f, 18.8f, .45f, 16.6f, 12.95f, plate = LEAF),
        "il" to Shape(box(11.8f, 14.9f, 2f), 11.8f, 19f, 1f, 7.6f, 10.5f, plate = IL),
        "dome" to Shape(box(10.4f, 18.8f, 2f), 10.4f, 19f, 1f, 3.6f, 13.4f, plate = DOME),
        "ksa" to Shape(box(8.9f, 19.4f, 2f), 8.9f, 17.8f, 0f, 17.8f, 12.3f),
        "th" to Shape(box(6f, 15.8f, 2f), 6f, 12f, 1f, 3.6f, 12.3f),
        "side" to Shape("0,0 L5.1,0 L8,6.4 L5.1,12.8 L0,12.8", 8f, 16f, 1f, 7.4f, 9.6f),
        "tri" to Shape("0,0 L3.5,0 C5.6,.1 7.5,1.2 7.5,3.2 C7.5,6.6 5.7,10.6 3.9,12.9 Q2.2,15.1 0,15.1", 7.5f, 15f, .9f, 4.6f, 10f),
        "flower" to Shape("0,1.2 C1.6,-.7 5.6,.2 5.2,3.9 C8.9,3.9 9.6,8 6.9,9.5 C8.4,13 5,15.4 2.4,13.6 Q1.4,15.2 0,15.2", 8.3f, 16.6f, .6f, 9f, 10.9f),
    )

    /** Outer line, inner line, fill, number; by day, by night, and in a drive by night (a drive by day wears the day's). */
    private val INKS: Map<Char, List<String>> = mapOf(
        'w' to listOf("444443 EDEDED FFFFFF 444443", "2E3D53 8C949E ADB7C5 1A2536", "444443 EDEDED DFE4EC 444443"),
        'g' to listOf("9BB385 FFFFFF 6C9F43 FFFFFF", "81986C 1A2536 A2CC80 1A2536", "81986C DFE4EC 6C9F43 DFE4EC"),
        'G' to listOf("9BB385 FFFFFF 478531 FFDC36", "81986C 1A2536 566A46 D8C148", "81986C DFE4EC 478531 FFDC36"),
        'b' to listOf("98ACCF FFFFFF 3878C7 FFFFFF", "7D92B4 1A2536 749FDA 1A2536", "647899 DFE4EC 3878C7 DFE4EC"),
        'n' to listOf("98ACCF FFFFFF 3878C7 FFDC36", "7D92B4 1A2536 2D679F D8C148", "647899 DFE4EC 3878C7 FFDC36"),
        'r' to listOf("DE9997 FFFFFF DA6161 FFFFFF", "A36765 1A2536 E28D8D 1A2536", "8C6765 DFE4EC DA6161 DFE4EC"),
        'y' to listOf("BCAB67 FFFFFF FFDC36 444443", "A0904F 1A2536 CEBC58 1A2536", "A0904F 1A2536 E6D263 444443"),
        'o' to listOf("D3B48F FFFFFF FFAF57 444443", "8E7357 1A2536 D89E62 1A2536", "8E7357 1A2536 D89E62 444443"),
        'B' to listOf("B6A170 FFFFFF 945E02 FFFFFF", "AB9973 1A2536 AB9973 1A2536", "AB9973 DFE4EC 945E02 DFE4EC"),
        'k' to listOf("444443 EDEDED FFFFFF 444443", "A36765 1A2536 C4CCD7 1A2536", "444443 EDEDED DFE4EC 444443"),
        'q' to listOf("D5E3FF 3878C7 3878C7 FFFFFF", "98ACCF 1A2536 749FDA 1A2536", "647899 DFE4EC 3878C7 DFE4EC"),
        'L' to listOf("9BB385 FFFFFF 6C9F43 444443", "81986C 1A2536 566A46 1A2536", "81986C DFE4EC 6C9F43 444443"),
        'l' to listOf("9BB385 FFFFFF 6C9F43 6C9F43", "81986C 1A2536 566A46 1A2536", "81986C DFE4EC 6C9F43 566A46"),
        'm' to listOf("BF969D FFFFFF 882841 882841", "9F7F85 1A2536 6C5057 1A2536", "BF969D DFE4EC 882841 6C5057"),
        'f' to listOf("44C435 FFFFFF 009900 444443", "81986C 1A2536 A2CC80 1A2536", "44C435 DFE4EC 009900 444443"),
    )
    private val DEEP = mapOf('b' to 0x3B6EA1, 'r' to 0xA0484A) // Israel's two deeper colors: the fill by night, the number in a drive

    /** Shape and color of a form: "g" is "rect.g", "br" the brown rectangle. */
    private fun split(form: String): Pair<String, Char> = when { form == "br" -> "rect" to 'B'; '.' in form -> form.substringBefore('.') to form.last(); else -> "rect" to form[0] }

    /** Every form of the table can be drawn: for the test. */
    internal fun known(form: String): Boolean = split(form).let { (s, c) -> s in SHAPES && c in INKS }
    internal fun allRules(): Map<String, List<Pair<String, String>>> = rules
    /** The four colors of a form (outer line, inner line, fill, number), for the test. */
    internal fun colors(form: String, look: Look): List<String> = INKS.getValue(split(form).second)[look.ordinal].split(' ')

    /** The width of a form's fill in dp for a number [text] dp wide. */
    internal fun fillWidth(form: String, text: Float): Float = SHAPES.getValue(split(form).first).let { maxOf(it.min, it.k * text + it.c) }

    /** Reads "x,y L x,y Q x,y x,y C ..." and mirrors it; x beyond the center moves out by [s], so a long number widens the middle alone. */
    private fun outline(def: String, s: Float, dx: Float, dy: Float): Path {
        val segs = ArrayList<FloatArray>()
        for (m in SEGMENT.findAll(def)) segs += NUMBER.findAll(m.value).map { it.value.toFloat() }.toList().toFloatArray()
        fun x(v: Float) = if (v > .01f) v + s else v
        val p = Path().apply { moveTo(dx, dy + segs[0][1]) }
        fun add(c: FloatArray, sign: Float) = when (c.size) {
            2 -> p.lineTo(dx + sign * x(c[0]), dy + c[1])
            4 -> p.quadTo(dx + sign * x(c[0]), dy + c[1], dx + sign * x(c[2]), dy + c[3])
            else -> p.cubicTo(dx + sign * x(c[0]), dy + c[1], dx + sign * x(c[2]), dy + c[3], dx + sign * x(c[4]), dy + c[5])
        }
        for (i in 1 until segs.size) add(segs[i], 1f)
        for (i in segs.size - 1 downTo 1) { // back up the left side: the same segment read from its end
            val c = segs[i]; val to = segs[i - 1]; val e = floatArrayOf(to[to.size - 2], to[to.size - 1])
            add(when (c.size) { 2 -> e; 4 -> floatArrayOf(c[0], c[1]) + e; else -> floatArrayOf(c[2], c[3], c[0], c[1]) + e }, -1f)
        }
        return p.apply { close() }
    }

    private val SEGMENT = Regex("[LQC]?[^LQC]+")
    private val NUMBER = Regex("-?\\d*\\.?\\d+")
    internal const val SP = 9.2f
    private const val RIM = 2f // both lines, dp
    private const val PAD = RIM + .6f // the peaks of a mitered line reach past it
    /** Saudi Arabia's outline and Thailand's garuda, dp from the badge's top center. */
    private const val KSA = "-6.9,.6 -6.9,2.3 -7.9,3 -8.1,3.7 -7.6,5.3 -7.7,7.2 -7.2,7.9 -7.1,9.4 -6.1,10.6 -5.5,13.7 -4.1,15.1 -3.2,17.4 -2.7,17.6 -.5,16.5 .6,16.5 2.2,15.1 4.4,14.1 6.5,11.6 7.7,9.1 7.5,4.4 5.9,2.7 4.6,3.9 3.2,4.1 .2,1.9 -2.1,2.4 -5.4,.6"
    private const val GARUDA = "-1.9,1.1 -1.1,1.8 -.5,1.5 0,1 .5,1.5 1.1,1.8 1.9,1.1 1.6,2.7 .6,3.1 -.6,3.1 -1.6,2.7"

    private val face: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    /** The badge at [d] pixels per dp of the browse map (a drive passes a larger one and [large]: its circle is 2 dp wider too).
     *  The turn card writes its number in [textSp] and asks for at least [minWidth] ([app.vela.ui.nav.cardBadge]). */
    fun bitmap(badge: Badge, look: Look, d: Float, large: Boolean = false, textSp: Float = SP, minWidth: Float = 0f): Bitmap {
        val (name, color) = split(badge.form)
        val shape = SHAPES.getValue(name)
        val ink = INKS.getValue(color)[look.ordinal].split(' ').map { it.toInt(16) or (0xFF shl 24) }.toIntArray()
        val deep = DEEP[color]?.takeIf { name == "il" }?.or(0xFF shl 24)
        if (deep != null) when (look) { Look.DAY -> ink[3] = ink[2]; Look.NIGHT -> ink[2] = deep; Look.DRIVE_NIGHT -> ink[3] = deep } // the number wears the sign's color on its plate
        fun by(day: Int, night: Int, drive: Int = day) = (when (look) { Look.DAY -> day; Look.NIGHT -> night; Look.DRIVE_NIGHT -> drive }) or (0xFF shl 24)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { typeface = face; textSize = textSp; textAlign = Paint.Align.CENTER }
        val width = maxOf(shape.min, shape.k * paint.measureText(badge.text) + shape.c, minWidth) + if (large && name == "round") 2f else 0f
        val s = (width - 2 * shape.half) / 2f
        val height = NUMBER.findAll(shape.path).last().value.toFloat()
        val w = width + 2 * PAD; val h = height + 2 * PAD
        val bmp = Bitmap.createBitmap(Math.ceil((w * d).toDouble()).toInt(), Math.ceil((h * d).toDouble()).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate((bmp.width - w * d) / 2f, (bmp.height - h * d) / 2f)
        c.scale(d, d)
        val mid = w / 2f
        val path = outline(shape.path, s, mid, PAD)
        paint.strokeJoin = if (shape.miter) Paint.Join.MITER else Paint.Join.ROUND
        paint.strokeMiter = 4f
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 2 * RIM; paint.color = ink[0]; c.drawPath(path, paint)
        paint.strokeWidth = RIM; paint.color = ink[1]; c.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.color = ink[2]; c.drawPath(path, paint)
        if (shape.band > 0f) {
            fun top(to: Float) = Path().apply { addRect(0f, 0f, w, PAD + to, Path.Direction.CW); op(path, Path.Op.INTERSECT) }
            if (shape.bar > 0f) { paint.color = ink[1]; c.drawPath(top(shape.bar), paint) }
            paint.color = when (name) {
                "cns" -> by(0xFFDC36, 0xE0C079); "insh" -> by(0x6C9F43, 0x566A46); "do" -> by(0xDA6161, 0xE28D8D); else -> by(0xDA6161, 0xBC5F5F)
            }
            c.drawPath(top(shape.band), paint)
        }
        val plate = by(0xFFFFFF, 0xC4CCD7, if (name == "il") 0xDFE4EC else 0xEBEEF2)
        shape.plate?.let { def ->
            paint.color = plate
            // A leaf stretches as a whole, the others in the middle.
            if (name == "leaf") { c.save(); c.translate(mid, PAD); c.scale(width / shape.min, 1f); c.drawPath(outline(def, 0f, 0f, 0f), paint); c.restore() }
            else c.drawPath(outline(def, s, mid, PAD), paint)
            if (name == "dome") { paint.color = ink[2]; c.drawCircle(mid, PAD + 4.4f, 1.1f, paint) }
        }
        if (name == "ksa") { paint.color = plate; c.drawPath(polygon(KSA, mid), paint) }
        if (name == "th") { paint.color = ink[3]; c.drawPath(polygon(GARUDA, mid), paint) }
        if (name == "flower") { paint.color = plate; c.drawOval(RectF(mid - width / 2 + 1.2f, PAD + 3.6f, mid + width / 2 - 1.2f, PAD + 12.6f), paint) }
        paint.color = ink[3]
        c.drawText(badge.text, mid, PAD + shape.ty + (textSp - SP) / 2f, paint) // a larger number stays centered
        return bmp
    }

    private fun polygon(def: String, mid: Float) = Path().apply {
        def.split(' ').forEachIndexed { i, p -> val x = mid + p.substringBefore(',').toFloat(); val y = PAD + p.substringAfter(',').toFloat(); if (i == 0) moveTo(x, y) else lineTo(x, y) }
        close()
    }
}
