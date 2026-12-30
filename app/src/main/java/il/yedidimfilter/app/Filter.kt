package il.yedidimfilter.app

import java.text.Normalizer
import java.util.Locale
import kotlin.math.*

internal data class Point(val lat: Double, val lon: Double) {
    val valid get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}
internal data class Fix(val point: Point, val accuracyM: Double, val ageSec: Double) {
    val usable get() = point.valid && accuracyM in 0.1..100.0 && ageSec in 0.0..30.0
}
internal data class Zone(val name: String, val vertices: List<Point>)
internal data class Candidate(val street: String, val number: String, val city: String, val crossStreet: String? = null,
                              val streetOnly: Boolean = false) {
    val query get() = when {
        crossStreet!=null -> "$street & $crossStreet, $city"
        streetOnly -> "$street, $city"
        else -> "$street $number, $city"
    }
    val display get() = when {
        crossStreet!=null -> "צומת $street / $crossStreet, $city, ישראל"
        streetOnly -> "$street, $city, ישראל"
        else -> "$query, ישראל"
    }
}
/** The extent of a named street, so a decision can depend on the nearest part of the whole street. */
internal data class StreetArea(val centre: Point,val north: Double,val south: Double,val east: Double,val west: Double) {
    fun nearestTo(p: Point): Point = Point(p.lat.coerceIn(south,north), p.lon.coerceIn(west,east))
}
internal data class Alert(val title: String, val text: String)
/** Quiet hours, in minutes from midnight; the window may cross midnight. */
internal fun quietAt(enabled: Boolean,start: Int,end: Int,minute: Int): Boolean {
    if(!enabled || start==end || minute !in 0..1439) return false
    val s=start.coerceIn(0,1439); val e=end.coerceIn(0,1439)
    return if(s<e) minute in s until e else minute>=s || minute<e
}
internal enum class Why(val label: String, val forward: Boolean = true) {
    WORD("מילת חירום"), ZONE("בתוך אזור שהגדרת"), AIR("רחוק מדי גם בקו אווירי", false),
    NEAR("זמן הנסיעה בטווח"), FAR("זמן הנסיעה ארוך מדי", false), ADDRESS("הכתובת לא זוהתה בוודאות"),
    PLACE("לא נמצאה התאמה מדויקת ויחידה לכתובת"),
    VENUE_CONFLICT("שם המקום והכתובת בהתראה אינם תואמים בוודאות"),
    STREET_NEAR("זוהה רחוב בלבד, והרחוב בטווח"), STREET_FAR("כל הרחוב רחוק מדי", false),
    MAIN_ROAD("ציר ראשי מהרשימה, בלי מספר בית", false),
    WHITE("מופיע ברשימה הלבנה"), BLACK("מופיע ברשימה השחורה", false),
    QUIET("שעות שקט: עוברות רק מילות חירום", false),
    LOCATION("אין מיקום מדויק ועדכני"),
    NETWORK("אין חיבור לאינטרנט"), SERVICE("שגיאה בשירות המפות"), QUOTA("מכסת המפות מוצתה"),
    KEY("חסר מפתח מפות או שהמפתח נדחה"), TIME("לא התקבלה החלטה תוך 15 שניות"),
    ROUTE("לא התקבל זמן נסיעה אמין"), HEALTH("הרשאה או מצב ההאזנה השתנו"),
    BUSY("עומס זמני במסנן"), ERROR("תקלה במסנן");
}
internal data class Decision(val why: Why, val address: String? = null, val destination: Point? = null,
                             val seconds: Double? = null, val detail: String? = null, val intersection: Boolean = false,
                             val code: String? = null) {
    val forward get() = why.forward
    val reason get() = why.label + if (!detail.isNullOrBlank()) ": $detail" else ""
    fun forwardSource(trial: Boolean): String? = when {
        !forward -> if(trial) "מצב ניסיון" else null
        why==Why.WORD -> "מילת חירום"
        why==Why.ZONE -> detail?.takeIf { it.isNotBlank() } ?: "לא ידוע"
        why==Why.NEAR -> "זמן נסיעה"
        why==Why.STREET_NEAR -> "רחוב בטווח"
        else -> "לא ידוע"
    }
    fun forwardSourceLine(trial: Boolean): String? = forwardSource(trial)?.let { "מקור ההעברה: $it" }
}
internal class GeoFailure(val why: Why) : Exception(why.name)
internal interface MapProvider {
    fun locate(candidates: List<Candidate>, limit: Deadline): Pair<Candidate, Point>?
    fun drivingSeconds(from: Point, to: Point, limit: Deadline): Double?
    /** Extent of a named street, used only when the alert carries no house number. */
    fun streetArea(candidates: List<Candidate>, limit: Deadline): Pair<Candidate, StreetArea>? = null
}
internal class Deadline(private val clock: () -> Long, span: Long = 15_000) {
    private val end = clock() + span
    fun remaining(): Long = (end - clock()).also { if (it <= 0) throw GeoFailure(Why.TIME) }
}

internal object AddressParser {
    private val marks = Regex("[\\p{M}\\p{Cf}]")
    private val validName = Regex("[\\p{L}][\\p{L}0-9 .'׳״\"’–-]{0,64}")
    private val streetNo = Regex("^(.+?)\\s+([0-9]{1,5}[א-תA-Za-z]?(?:[/–-][0-9]{1,5})?)$")
    private val separator = Regex("(?:^|[\\n:;.!?]|\\s[|–—]\\s)\\s*")
    // Consecutive short dotted initials are part of the street, not sentence breaks.
    private val dotted = Regex("""(?<![\p{L}\p{N}.])(?:\p{L}{1,2}\.){2,}(?=\s|$)""")
    private val postal = Regex("[0-9]{7}")
    private val innerStreetAlias = Regex("""^([\p{L}][\p{L} .'׳״"’–-]{0,39})\s+\(([\p{L}][\p{L}'׳״"’–-]{0,29})\)\s+([\p{L}][\p{L} .'׳״"’–-]{0,39})$""")
    private val crossingLead = Regex("""^(?:בצומת|צומת|ברחוב|רחוב)\s+""")
    private val roadName = Regex("""[\p{L}][\p{L} .'׳״"’–-]{0,64}""")
    private val intro = Regex("^(?:הכתובת|כתובת(?:\\s+האירוע)?|מיקום(?:\\s+האירוע)?|רחוב|רח[׳']|נמצא ב|אירוע ב)\\s*[:–-]?\\s+", RegexOption.IGNORE_CASE)
    private val country = Regex("(?iu)(?<![\\p{L}])(?:ישראל|Israel)(?![\\p{L}])")
    fun clean(s: String): String = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKC), "")
    fun canon(s: String): String = clean(s).lowercase(Locale.ROOT).replace(Regex("^(?:רחוב|רח[׳']|street)\\s+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]"), "")
    // A house-number separator carries meaning: 12/345 is not 12345.
    private val numberSeparators=Regex("""\s*([/-])\s*""")
    fun canonNumber(s: String): String = clean(s).trim().lowercase(Locale.ROOT).replace('–','-')
        .replace(numberSeparators,"$1")
    data class AddressSlot(val leading: String,val city: String,val postalSuffix: Boolean=false)
    fun slots(raw: String): List<AddressSlot> {
        val text=clean(raw).replace('\r','\n')
        return country.findAll(text).mapNotNull { end ->
            val before=text.substring(0,end.range.first).trimEnd()
            if(!before.endsWith(',')) return@mapNotNull null
            var fields=before.dropLast(1).trimEnd()
            val hasPostal=postal.matches(fields.substringAfterLast(',').trim())
            if(hasPostal) fields=fields.substringBeforeLast(',',"").trimEnd()
            val cityPos=fields.lastIndexOf(',')
            if(cityPos<0) return@mapNotNull null
            val city=fields.substring(cityPos+1).trim()
            if(!validName.matches(city)) return@mapNotNull null
            val chunk=fields.substring(0,cityPos).takeLast(512).trim()
            val protected=dotted.findAll(chunk).map { it.range }.toList()
            val cut=separator.findAll(chunk).filterNot { split ->
                chunk.getOrNull(split.range.first)=='.' && protected.any { split.range.first in it }
            }.lastOrNull()?.range?.last?.plus(1) ?: 0
            val slot=AddressSlot(chunk.substring(cut).trim(),city,hasPostal)
            // Postal suffix is recognized only on an independently complete postal address.
            slot.takeUnless { hasPostal && numberedSlot(it)==null }
        }.toList()
    }
    private val oneWord = Regex("""[\p{L}'׳]{2,12}""")
    /**
     * A street written with an alternate name in parentheses offers two forms of the same address.
     * Both are offered as candidates; each still has to pass the identical strict verification.
     */
    private fun streetForms(part: String,city: String): List<Candidate> {
        if(!validName.matches(city) || part.any { it=='\r' || it=='\n' }) return emptyList()
        val item=streetNo.matchEntire(intro.replaceFirst(part.trim(),"")) ?: return emptyList()
        val rawStreet=item.groupValues[1].trim()
        val alt=innerStreetAlias.matchEntire(rawStreet)
        val reduced=if(alt==null) rawStreet else "${alt.groupValues[1].trim()} ${alt.groupValues[3].trim()}"
        val full=alt?.takeIf { oneWord.matches(it.groupValues[2].trim()) }
            ?.let { "${it.groupValues[1].trim()} ${it.groupValues[2].trim()} ${it.groupValues[3].trim()}" }
        fun form(street: String): Candidate? = street
            .takeIf { validName.matches(it) && it.split(Regex("\\s+")).size<=6 }
            ?.let { Candidate(it,item.groupValues[2],city) }
        return listOfNotNull(form(reduced),full?.let(::form)).distinct()
    }
    fun numbered(part: String,city: String): Candidate? = streetForms(part,city).firstOrNull()
    private fun numberedVariants(slot: AddressSlot): List<Candidate> {
        val (leading,city,_)=slot
        val parts=leading.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val parsed=parts.map { it to streetForms(it,city) }
        val numbered=parsed.filter { it.second.isNotEmpty() }
        // Exactly one field may carry the house number. A venue or campus name before it is fine, but any other
        // field with a number keeps the address unresolved instead of silently choosing between addresses.
        if(numbered.size==1 && parsed.none { it.second.isEmpty() && it.first.any(Char::isDigit) }) return numbered.single().second
        if(numbered.isNotEmpty()) return emptyList()
        // No house number anywhere: the street alone is still worth checking, and only the whole street can decide.
        val names=parts.filter { it.none(Char::isDigit) && validName.matches(it) && it.split(Regex("\\s+")).size<=6 }
        if(names.size!=1) return emptyList()
        return listOf(Candidate(names.single(),"",city,streetOnly=true))
    }
    private fun numberedSlot(slot: AddressSlot): Candidate? = numberedVariants(slot).firstOrNull()
    private fun crossing(slot: AddressSlot): Candidate? {
        val pair=slot.leading.split('/')
        if(slot.postalSuffix || pair.size!=2) return null
        val first=crossingLead.replaceFirst(pair[0].trim(),"")
        val second=crossingLead.replaceFirst(pair[1].trim(),"")
        if(!roadName.matches(first) || !roadName.matches(second) || first.split(Regex("\\s+")).size>6 ||
            second.split(Regex("\\s+")).size>6 || canon(first)==canon(second) ||
            locativeStreet(first)?.let(::canon)==canon(second)) return null
        return Candidate(first,"",slot.city,crossStreet=second)
    }
    fun locativeStreet(street: String): String? = street.takeIf {
        it.length>2 && it.startsWith('ב') && it[1] in 'א'..'ת'
    }?.drop(1)
    fun parse(raw: String): List<Candidate> {
        val slots=slots(raw).distinct()
        val crossings=slots.mapNotNull(::crossing)
        if(crossings.isNotEmpty()) return if(slots.size==1) crossings else emptyList()
        val perSlot=slots.map(::numberedVariants)
        val found=perSlot.mapNotNull { it.firstOrNull() }.distinct().singleOrNull() ?: return emptyList()
        return perSlot.filter { it.firstOrNull()==found }.flatten().distinct().flatMap { c ->
            val unprefixed=locativeStreet(c.street)
            if(unprefixed==null) listOf(c) else listOf(c.copy(street=unprefixed),c)
        }.distinct()
    }

}

internal object Geometry {
    private fun cross(a: Point, b: Point, p: Point) = (b.lon - a.lon) * (p.lat - a.lat) - (b.lat - a.lat) * (p.lon - a.lon)
    private fun on(a: Point, b: Point, p: Point) = abs(cross(a,b,p)) < 1e-11 &&
        p.lat >= min(a.lat,b.lat)-1e-9 && p.lat <= max(a.lat,b.lat)+1e-9 &&
        p.lon >= min(a.lon,b.lon)-1e-9 && p.lon <= max(a.lon,b.lon)+1e-9
    private fun intersects(a: Point,b: Point,c: Point,d: Point): Boolean {
        val one=cross(a,b,c); val two=cross(a,b,d); val three=cross(c,d,a); val four=cross(c,d,b)
        return (one * two < 0 && three * four < 0) || on(a,b,c) || on(a,b,d) || on(c,d,a) || on(c,d,b)
    }
    fun valid(points: List<Point>): Boolean {
        if (points.size !in 3..100 || points.any { !it.valid } || points.distinct().size != points.size) return false
        val base = points.first()
        if (abs((1 until points.lastIndex).sumOf { cross(base,points[it],points[it+1]) }) < 1e-12) return false
        for (i in points.indices) for (j in i+2 until points.size) {
            if (i == 0 && j == points.lastIndex) continue
            if (intersects(points[i], points[(i+1)%points.size], points[j], points[(j+1)%points.size])) return false
        }
        return true
    }
    fun contains(points: List<Point>, p: Point): Boolean {
        if (points.size < 3 || !p.valid) return false
        var inside = false
        var a = points.last()
        for (b in points) {
            if (on(a,b,p)) return true
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon-a.lon)*(p.lat-a.lat)/(b.lat-a.lat)+a.lon) inside = !inside
            a = b
        }
        return inside
    }
    fun distance(a: Point, b: Point): Double {
        val lat = Math.toRadians(b.lat-a.lat); val lon = Math.toRadians(b.lon-a.lon)
        val h = sin(lat/2).pow(2) + cos(Math.toRadians(a.lat))*cos(Math.toRadians(b.lat))*sin(lon/2).pow(2)
        return 2*6_371_008.8*asin(sqrt(h.coerceIn(0.0,1.0)))
    }
}

/** Two road names match when they are equal after dropping the road-type word and the street prefix. */
internal fun roadKey(s: String): String =
    AddressParser.canon(s.trim().replace(Regex("^(?:שדרות|שדרת|דרך|כביש\\s+מהיר|כביש)\\s+"), ""))

/** A list entry matches when it appears in the alert after both are reduced to lower case and single spaces. */
internal fun listMatch(entry: String, alert: Alert): Boolean {
    val needle=entry.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    if(needle.isEmpty()) return false
    val hay=(alert.title+"\n"+alert.text).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    return hay.contains(needle)
}

internal class Filter(private val provider: MapProvider, private val online: () -> Boolean, private val origin: (Deadline) -> Fix?,
                      private val lastGeocode: () -> GeocodeDiagnostic? = { null }) {
    fun decide(alert: Alert, words: List<String>, zones: List<Zone>, maxMinutes: Int, limit: Deadline,
               venueAliases: List<VenueAlias> = emptyList(), quiet: Boolean = false,
               mainRoads: List<String> = emptyList(), white: List<String> = emptyList(),
               black: List<String> = emptyList()): Decision {
        var address: String? = null
        var destination: Point? = null
        var intersection=false
        try {
            limit.remaining()
            urgent(alert, words)?.let { return Decision(Why.WORD, AddressParser.parse(alert.text).lastOrNull()?.takeIf { c -> c.crossStreet==null }?.display, detail = it) }
            if(quiet) return Decision(Why.QUIET)
            // His own lists decide before any Google call: white always forwards, black always filters, white wins.
            val addressGuess=AddressParser.parse(alert.text).lastOrNull()?.takeIf { it.crossStreet==null }?.display
            if(white.any { listMatch(it,alert) }) return Decision(Why.WHITE,addressGuess,detail=white.first { listMatch(it,alert) }.trim())
            if(black.any { listMatch(it,alert) }) return Decision(Why.BLACK,addressGuess,detail=black.first { listMatch(it,alert) }.trim())
            val streetCandidates=AddressParser.parse(alert.text)
            address=streetCandidates.lastOrNull()?.takeIf { it.crossStreet==null }?.display
            if(!online()) return Decision(Why.NETWORK,address)
            val alias=VenueAlias.resolve(alert.text,venueAliases)
            if(alias.conflict) return Decision(Why.VENUE_CONFLICT)
            // A confirmed venue address beats a street-only guess for the same text.
            val candidates=if(streetCandidates.isEmpty() || (alias.address!=null && streetCandidates.all { it.streetOnly }))
                listOfNotNull(alias.address) else streetCandidates
            if(candidates.isEmpty()) return Decision(Why.ADDRESS)
            if(candidates.all { it.streetOnly }) {
                // A road he listed is always filtered without a house number, so no call is needed at all.
                if(candidates.any { c -> mainRoads.any { roadKey(it)==roadKey(c.street) } }) return Decision(Why.MAIN_ROAD, address)
                // Without a house number only the whole street can decide, and only when every part of it is far.
                val area=provider.streetArea(candidates,limit) ?: return Decision(Why.PLACE, address, code=lastGeocode()?.code)
                limit.remaining()
                address=area.first.display
                val here=origin(limit)?.takeIf { it.usable } ?: return Decision(Why.LOCATION, address)
                limit.remaining()
                if(!online()) return Decision(Why.NETWORK, address)
                // Drive time to the closest part of the street is the only thing that decides here. A drawn
                // area does not pull a main road in (his choice, 30 Dec: drop the touching rule).
                val box=area.second
                val nearest=box.nearestTo(here.point)
                // Clearly out of reach even at 120 km/h: no drive-time call is needed.
                val lower=Geometry.distance(here.point, nearest) - here.accuracyM*2 - here.ageSec*(120_000.0/3600) - 100.0
                if(lower > maxMinutes*2_000.0) return Decision(Why.STREET_FAR, address)
                // Otherwise the same live drive time decides, measured to the closest part of the street,
                // with a minute of slack so an unclear answer keeps the alert.
                val seconds=provider.drivingSeconds(here.point, nearest, limit)
                limit.remaining()
                if(seconds==null || !seconds.isFinite() || seconds < 0) return Decision(Why.ROUTE, address)
                return Decision(if(seconds <= maxMinutes*60.0 + 60.0) Why.STREET_NEAR else Why.STREET_FAR, address, seconds=seconds)
            }
            val match = provider.locate(candidates, limit) ?: return Decision(Why.PLACE, address, code=lastGeocode()?.code)
            limit.remaining()
            if (!match.second.valid) return Decision(Why.PLACE, address, code=lastGeocode()?.code)
            address = match.first.display
            destination = match.second
            intersection = match.first.crossStreet!=null
            val approxCode = if(lastGeocode()?.status==GeocodeStatus.INTERPOLATED) GeocodeDiagnostic(GeocodeStatus.INTERPOLATED).code else null
            zones.firstOrNull { Geometry.contains(it.vertices, destination) }?.let { return Decision(Why.ZONE, address, destination, detail=it.name, intersection=intersection, code=approxCode) }
            val here = origin(limit)?.takeIf { it.usable } ?: return Decision(Why.LOCATION, address, destination, intersection=intersection, code=approxCode)
            limit.remaining()
            if (!online()) return Decision(Why.NETWORK, address, destination, intersection=intersection, code=approxCode)
            // Allow for source accuracy, a 30-second-old fix and street-entrance uncertainty before any straight-line reject.
            val lower = Geometry.distance(here.point, destination) - here.accuracyM * 2 - here.ageSec * (120_000.0 / 3600) - 100.0
            if (lower > maxMinutes * 2_000.0) return Decision(Why.AIR, address, destination, intersection=intersection, code=approxCode)
            val seconds = provider.drivingSeconds(here.point, destination, limit)
            limit.remaining()
            if (seconds == null || !seconds.isFinite() || seconds < 0) return Decision(Why.ROUTE, address, destination, intersection=intersection, code=approxCode)
            return Decision(if (seconds <= maxMinutes * 60.0) Why.NEAR else Why.FAR, address, destination, seconds, intersection=intersection, code=approxCode)
        } catch (e: GeoFailure) { return Decision(e.why, address, destination, intersection=intersection) }
          catch (_: Exception) { return Decision(Why.ERROR, address, destination, intersection=intersection) }
    }
    companion object {
        val defaultWords = listOf("ילד", "תינוק", "פעוט", "נעול", "לכוד")
        fun urgent(alert: Alert, words: List<String>): String? {
            val text = AddressParser.clean(alert.title + "\n" + alert.text).lowercase(Locale.ROOT)
            return words.firstOrNull { term ->
                val clean = AddressParser.clean(term).trim().lowercase(Locale.ROOT)
                if (clean.isBlank()) false else {
                    val hebrew = clean.all { it in 'א'..'ת' }
                    val forms = if (hebrew) "[ובכלמהש]{0,3}${Regex.escape(clean)}(?:ים|ות|ה|ת)?" else Regex.escape(clean)
                    Regex("(?<![\\p{L}\\p{N}])$forms(?![\\p{L}\\p{N}])").containsMatchIn(text)
                }
            }
        }
    }
}
