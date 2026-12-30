package il.yedidimfilter.app

import org.junit.Assert.*
import org.junit.Test

class VenueAliasTest {
    private val city="עיר בדיקה"
    private val venue="מרכז הדוגמה"
    private val confirmed=checkNotNull(VenueAlias.create(venue,city,"שדרת הדוגמה 25"))
    private val aliasText="במרכז הדוגמה, עיר בדיקה, ישראל. פרטים סינתטיים"
    private val inside=Point(1.0,2.0)
    private val zone=Zone("אזור סינתטי",listOf(Point(0.9,1.9),Point(0.9,2.1),Point(1.1,2.1),Point(1.1,1.9)))
    private class Provider(val point: Point) : MapProvider {
        val requests=mutableListOf<List<Candidate>>()
        var exact=true
        override fun locate(candidates:List<Candidate>,limit:Deadline):Pair<Candidate,Point>? {
            requests+=candidates
            return if(exact) candidates.single() to point else null
        }
        override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double?=error("must not call Routes")
    }
    @Test fun knownVenueUsesOnlyStoredPostalAddressAndMustStillPassGeocoding() {
        val provider=Provider(inside)
        val filter=Filter(provider,{true},{error("must not get location")})
        fun run(text:String=aliasText,entries:List<VenueAlias> = listOf(confirmed),title:String="")=
            filter.decide(Alert(title,text),listOf("דחוף"),listOf(zone),10,Deadline({0}),entries)
        val match=run()
        assertEquals(Why.ZONE,match.why); assertEquals(zone.name,match.forwardSource(false))
        assertEquals(confirmed.address.display,match.address); assertNull(match.seconds)
        assertEquals(listOf(listOf(confirmed.address)),provider.requests)
        provider.requests.clear()
        provider.exact=false
        val rejected=run()
        assertEquals(Why.PLACE,rejected.why); assertTrue(rejected.forward)
        assertEquals("במרכז הדוגמה, עיר בדיקה, ישראל",rejected.address)
        assertEquals(listOf(listOf(confirmed.address)),provider.requests)
        provider.requests.clear()
        assertEquals(Why.WORD,run(title="דחוף").why)
        assertEquals(Why.PLACE,run(entries=emptyList()).why)
        assertTrue(provider.requests.isEmpty())
    }
    @Test fun aliasMatchingIsBoundedToOneExplicitVenueAndCity() {
        val entries=listOf(confirmed)
        assertEquals(confirmed.address,VenueAlias.resolve("במרכז הדוגמה (אולם בדיקה), עיר בדיקה, ישראל",entries).address)
        assertEquals(confirmed.address,VenueAlias.resolve("במרכז הדוגמה, שדרת הדוגמה 25, עיר בדיקה, ישראל",entries).address)
        for(raw in listOf("ליד מרכז הדוגמה, עיר בדיקה, ישראל","מרכז הדוגמה החדש, עיר בדיקה, ישראל",
            "מרכז הדוגמה, עיר אחרת, ישראל","מרכז הדוגמה, עיר בדיקה","מרכז הדוגמה")) {
            assertNull(raw,VenueAlias.resolve(raw,entries).address)
        }
        val other=checkNotNull(VenueAlias.create("אולם בדיקה",city,"שדרת הדוגמה 88"))
        assertTrue(VenueAlias.resolve("מרכז הדוגמה (אולם בדיקה), עיר בדיקה, ישראל",listOf(confirmed,other)).conflict)
        val provider=Provider(inside)
        val filter=Filter(provider,{true},{error("must not get location")})
        for(raw in listOf("מרכז הדוגמה (אולם בדיקה), שדרת הדוגמה 52, עיר בדיקה, ישראל",
            "מרכז הדוגמה, שדרת הדוגמה 52, עיר בדיקה, ישראל", "מרכז הדוגמה, שדרת הדוגמה, עיר בדיקה, ישראל",
            "$aliasText\nשדרת דוגמה 52, עיר בדיקה, ישראל")) {
            val d=filter.decide(Alert("",raw),emptyList(),listOf(zone),10,Deadline({0}),entries)
            assertEquals(raw,Why.VENUE_CONFLICT,d.why); assertTrue(d.forward)
        }
        assertTrue(provider.requests.isEmpty())
    }
    @Test fun editedAliasChangesThePostalQueryAndRemovedAliasIsNotUsed() {
        val edited=checkNotNull(VenueAlias.create(venue,city,"שדרת הבדיקה 79"))
        assertEquals(edited.address,VenueAlias.resolve(aliasText,listOf(edited)).address)
        assertNull(VenueAlias.resolve(aliasText,emptyList()).address)
        assertEquals(listOf(confirmed,VenueAlias.create("מבנה בדיקה",city,"שדרת הבדיקה 79")),
            VenueAlias.parseImport("מרכז הדוגמה | עיר בדיקה | שדרת הדוגמה 25\nמבנה בדיקה | עיר בדיקה | שדרת הבדיקה 79"))
        assertNull(VenueAlias.parseImport("מרכז הדוגמה | עיר בדיקה | שדרת הדוגמה"))
        assertNull(VenueAlias.parseImport("מרכז הדוגמה | עיר בדיקה | שדרת הדוגמה 25\nמרכז הדוגמה | עיר בדיקה | שדרת הבדיקה 79"))
    }
}
