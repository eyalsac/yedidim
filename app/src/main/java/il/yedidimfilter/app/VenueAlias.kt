package il.yedidimfilter.app

import java.util.Locale

/** A user-confirmed alias for a postal address. No coordinates or remote place lookup are stored. */
internal data class VenueAlias private constructor(val name: String,val address: Candidate) {
    val key get() = nameKey(name) to nameKey(address.city)
    val streetLine get() = "${address.street} ${address.number}"
    data class Lookup(val address: Candidate?=null,val conflict: Boolean=false)
    companion object {
        const val LIMIT=60
        private const val NAME="""[\p{L}][\p{L}\p{N} '׳״\"’–-]{0,79}"""
        private val plain=Regex(NAME)
        private val named=Regex("""^($NAME)(?:\s*\(($NAME)\))?$""")
        private val spaces=Regex("""\s+""")
        private fun nameKey(s: String): String=AddressParser.clean(s).trim().lowercase(Locale.ROOT)
            .replace('״','"').replace('׳','\'').replace('’','\'').replace('–','-').replace(spaces," ")
        private fun names(s: String): Set<String> {
            val m=named.matchEntire(s.trim()) ?: return emptySet()
            return m.groupValues.drop(1).filter { it.isNotBlank() }.flatMap { raw ->
                val v=nameKey(raw)
                if(v.length>2 && v[0]=='ב' && v[1] in 'א'..'ת') listOf(v,v.drop(1)) else listOf(v)
            }.toSet()
        }
        fun create(name: String,city: String,streetLine: String): VenueAlias? {
            val n=AddressParser.clean(name).trim(); val c=AddressParser.clean(city).trim()
            val line=AddressParser.clean(streetLine).trim()
            if(!plain.matches(n) || line.length>90) return null
            val address=AddressParser.numbered(line,c) ?: return null
            return VenueAlias(n,address)
        }
        /** Only inspect a whole location field anchored to an explicit city and country. */
        fun resolve(text: String,entries: List<VenueAlias>): Lookup {
            if(entries.isEmpty()) return Lookup()
            val slots=AddressParser.slots(text).distinct()
            if(slots.size!=1) return Lookup(conflict=slots.size>1 && slots.any { slot ->
                val labels=names(slot.leading.substringBefore(','))
                entries.any { it.key.first in labels && it.key.second==nameKey(slot.city) }
            })
            val slot=slots.single()
            val fields=slot.leading.split(',')
            val labels=names(fields.first())
            val city=nameKey(slot.city)
            val matching=entries.filter { it.key.first in labels && it.key.second==city }
            if(matching.isEmpty()) return Lookup()
            val target=matching.map { it.address }.distinctBy { postalIdentity(it) }.singleOrNull() ?: return Lookup(conflict=true)
            // Extra, incomplete or conflicting address information must not be silently discarded.
            if(fields.size>2) return Lookup(conflict=true)
            if(fields.size==2) {
                val supplied=AddressParser.numbered(fields[1],slot.city) ?: return Lookup(conflict=true)
                if(postalIdentity(supplied)!=postalIdentity(target)) return Lookup(conflict=true)
            }
            return Lookup(target)
        }
        private fun postalIdentity(c: Candidate)=Triple(nameKey(c.street),AddressParser.canonNumber(c.number),nameKey(c.city))
        fun parseImport(raw: String): List<VenueAlias>? {
            if(raw.length>16_000) return null
            val lines=raw.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            if(lines.isEmpty() || lines.size>LIMIT) return null
            val entries=lines.map { line ->
                val cells=line.split('|')
                if(cells.size!=3) return null
                create(cells[0],cells[1],cells[2]) ?: return null
            }
            return entries.takeIf { items -> items.map { it.key }.distinct().size==items.size }
        }
    }
}
