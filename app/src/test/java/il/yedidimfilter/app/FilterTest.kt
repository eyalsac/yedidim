package il.yedidimfilter.app

import org.junit.Test
import org.junit.Assert.*

class FilterTest {
    private val input=Alert("פנצ'ר","באלמוני 10, עיר בדיקה, ישראל. פרטים סינתטיים")
    private val there=Point(1.78,2.22)
    private val close=Fix(Point(1.779,2.223),12.0,1.0)
    private val square=listOf(Point(1.77,2.21),Point(1.77,2.23),Point(1.79,2.23),Point(1.79,2.21))
    private class Maps(val point: Point, var seconds: Double? = 420.0): MapProvider {
        val calls=mutableListOf<String>()
        var geo: (() -> Unit)?=null
        var route: (() -> Unit)?=null
        var exact=true
        override fun locate(candidates: List<Candidate>,limit: Deadline): Pair<Candidate,Point>? {
            calls+="geo"; geo?.invoke(); return if(exact) candidates.first() to point else null
        }
        override fun drivingSeconds(from: Point,to: Point,limit: Deadline): Double? { calls+="route"; route?.invoke(); return seconds }
    }
    @Test fun syntheticSampleTriesWithoutThenWithPrefix() {
        val c=AddressParser.parse(input.text)
        assertEquals(listOf("אלמוני","באלמוני"),c.map { it.street });assertEquals("10",c.first().number);assertEquals("עיר בדיקה",c.first().city)
    }
    @Test fun formatVariantsAndAddressParts() {
        val c=AddressParser.parse("\u200fרכב נעול\nכתובת האירוע: רחוב יפו 18א, עיר בדיקה, ישראל\nפרטים נוספים").single()
        assertEquals("יפו",c.street); assertEquals("18א",c.number)
        assertEquals("Fixture Road",AddressParser.parse("Address: Fixture Road 19, Fixture City, Israel.").single().street)
    }
    @Test fun missingNumberMalformedAndConflictingAddressesFailOpen() {
        // A street without a house number is kept, but only as a street to judge as a whole.
        assertTrue(AddressParser.parse("יפו, עיר בדיקה, ישראל").all { it.streetOnly })
        listOf("הודעה בלבד", "יפו 14, עיר בדיקה, ישראל. יפו 15, עיר בדיקה, ישראל", "עיר בדיקה, ישראל").forEach {
            assertTrue(it,AddressParser.parse(it).isEmpty())
        }
    }
    @Test fun namedVenueAliasDoesNotObscureACompleteStreetAddress() {
        val destination=Candidate("שדרת הדוגמה","25","עיר בדיקה")
        val withVenue="במרכז הדוגמה (אולם הבדיקה), שדרת הדוגמה 25, עיר בדיקה, ישראל. פרטים סינתטיים"
        assertEquals(listOf(destination),AddressParser.parse(withVenue))
        for(input in listOf(
            "שדרת הבדיקה 27 (אולם הבדיקה), שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "$withVenue. שדרת הדוגמה 27, עיר בדיקה, ישראל"
        )) assertTrue(input,AddressParser.parse(input).isEmpty())
        assertTrue(AddressParser.parse("במרכז הדוגמה (אולם הבדיקה), שדרת הדוגמה, עיר בדיקה, ישראל").all { it.streetOnly })
        // One numbered field among venue or description fields is still a single address.
        assertEquals(listOf(destination),AddressParser.parse("במרכז הדוגמה (אולם הבדיקה, שדרת הדוגמה 25, עיר בדיקה, ישראל"))
        assertEquals(listOf(destination),AddressParser.parse("במרכז הדוגמה (אולם הבדיקה), חצר הבדיקה, שדרת הדוגמה 25, עיר בדיקה, ישראל"))
        val maps=Maps(there)
        val filter=Filter(maps,{true},{close})
        assertEquals(Why.NEAR,filter.decide(Alert("שינוע",withVenue),emptyList(),emptyList(),10,Deadline({0})).why)
        assertEquals(listOf("geo","route"),maps.calls)
        maps.calls.clear()
        assertEquals(Why.ADDRESS,filter.decide(Alert("שינוע","במרכז הדוגמה (אולם הבדיקה), עיר בדיקה, ישראל"),
            emptyList(),emptyList(),10,Deadline({0})).why)
        assertTrue(maps.calls.isEmpty())
    }
    @Test fun numberedStreetRetainsInitialsAndSeparatesExplicitPostalCodeAndInlineAlias() {
        val address=Candidate("א.ב. דוגמה","25","עיר בדיקה")
        assertEquals(address,AddressParser.parse("א.ב. דוגמה 25, עיר בדיקה, ישראל. מלל").single())
        assertEquals(address,AddressParser.parse("מלל קודם. א.ב. דוגמה 25, עיר בדיקה, ישראל").single())
        val embedded=Candidate("ניסוי דוגמה","25","עיר בדיקה")
        // The parenthetical alternate name is offered as a second form of the same address, never as another address.
        val withAlternate=listOf(embedded,Candidate("ניסוי חלופי דוגמה","25","עיר בדיקה"))
        assertEquals(withAlternate,AddressParser.parse("ניסוי (חלופי) דוגמה 25, עיר בדיקה, ישראל"))
        assertEquals(withAlternate,AddressParser.parse("מתחם בדיקה, ניסוי (חלופי) דוגמה 25, עיר בדיקה, 9876543, ישראל"))
        assertEquals(listOf(embedded),AddressParser.parse("ניסוי דוגמה 25, עיר בדיקה, 9876543, ישראל"))
        assertTrue(AddressParser.parse("ניסוי דוגמה, עיר בדיקה, 9876543, ישראל").all { it.streetOnly })
        for(raw in listOf("ניסוי (חלופי 9) דוגמה 25, עיר בדיקה, ישראל",
            "ניסוי (חלופי) (עוד) דוגמה 25, עיר בדיקה, ישראל", "ניסוי (ליד הכניסה) דוגמה 25, עיר בדיקה, ישראל",
            "ניסוי דוגמה 25, עיר בדיקה, 98765, ישראל",
            "ניסוי דוגמה 25, עיר בדיקה, 9876543, עיר אחרת, ישראל")) {
            assertTrue(raw,AddressParser.parse(raw).isEmpty())
        }
    }
    @Test fun oneNumberedFieldAmongVenueAndDescriptionFieldsIsStillOneAddress() {
        val destination=Candidate("שדרת הדוגמה","8","עיר בדיקה")
        assertEquals(listOf(destination),AddressParser.parse("במקום הדוגמה - סניף בדיקה, עיר בדיקה (כשר), שדרת הדוגמה 8, עיר בדיקה, 9876543, ישראל"))
        assertEquals(listOf(destination),AddressParser.parse("במקום הדוגמה, שדרת הדוגמה 8, עיר בדיקה, ישראל"))
        // Two numbered fields, or any other field with a number, stay unresolved.
        for(raw in listOf(
            "בבית הספר הדוגמה, שדרת הדוגמה 8, מגרש חניה (בתשלום, חצר הבדיקה 4, עיר בדיקה, 96228, ישראל",
            "במקום הדוגמה (סניף 230), שדרת הדוגמה 8, עיר בדיקה, ישראל",
            "שדרת הדוגמה 8, קומה 3, עיר בדיקה, ישראל")) {
            assertTrue(raw,AddressParser.parse(raw).isEmpty())
        }
    }
    @Test fun namedStreetPairMustBeOneExplicitIntersectionAndUnknownPairHasNoNavigationPoint() {
        val pair="בדוגמה/ניסוי בדיקה, עיר בדיקה, ישראל. פרטים סינתטיים"
        assertEquals(Candidate("בדוגמה","","עיר בדיקה",crossStreet="ניסוי בדיקה"),AddressParser.parse(pair).single())
        assertEquals("12/4",AddressParser.parse("דוגמה 12/4, עיר בדיקה, ישראל").single().number)
        for(raw in listOf("ניסוי / דוגמה / הדגמה, עיר בדיקה, ישראל", "ניסוי / ניסוי, עיר בדיקה, ישראל",
            "בדוגמה / דוגמה, עיר בדיקה, ישראל", "ניסוי / 25, עיר בדיקה, ישראל", "ניסוי / דוגמה, עיר בדיקה",
            "$pair. דוגמה 25, עיר בדיקה, ישראל")) assertTrue(raw,AddressParser.parse(raw).isEmpty())
        val map=Maps(there); val filter=Filter(map,{true},{error("intersection test must not check origin")})
        val hit=filter.decide(Alert("",pair),emptyList(),listOf(Zone("אזור בדיקה",square)),10,Deadline({0}))
        assertTrue(hit.intersection); assertEquals(Why.ZONE,hit.why); assertEquals(there,hit.destination)
        assertEquals(listOf("geo"),map.calls)
        map.calls.clear(); map.exact=false
        val uncertain=filter.decide(Alert("",pair),emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.PLACE,uncertain.why); assertTrue(uncertain.forward); assertFalse(uncertain.intersection)
        assertNull(uncertain.address); assertNull(uncertain.destination); assertNull(uncertain.seconds)
        assertEquals(listOf("geo"),map.calls)
    }
    @Test fun exactIntersectionOutsidePolygonsUsesExistingDriveTimeAndTrialLabel() {
        val pair=Alert("", "צומת דוגמה / ניסוי, עיר בדיקה, ישראל")
        val maps=Maps(there,661.0)
        val filter=Filter(maps,{true},{close})
        val far=filter.decide(pair,emptyList(),emptyList(),10,Deadline({0}))
        assertTrue(far.intersection); assertEquals(Why.FAR,far.why); assertEquals(661.0,far.seconds)
        assertEquals("מצב ניסיון",far.forwardSource(true)); assertEquals(listOf("geo","route"),maps.calls)
        maps.calls.clear()
        assertEquals(Why.WORD,filter.decide(pair.copy(title="דחוף"),listOf("דחוף"),emptyList(),10,Deadline({0})).why)
        assertTrue(maps.calls.isEmpty())
    }
    @Test fun venueNameBeforeACompleteNumberedStreetIsNotTreatedAsAnotherAddress() {
        val destination=Candidate("שדרת הדוגמה","9","עיר בדיקה")
        for(raw in listOf(
            "במכללת הדוגמה קמפוס בדיקה, שדרת הדוגמה 9, עיר בדיקה, ישראל. פרטים סינתטיים",
            "במכללת הדוגמה קמפוס בדיקה, שדרת הדוגמה 9, עיר בדיקה, 9876543, ישראל")) {
            assertEquals(raw,listOf(destination),AddressParser.parse(raw))
        }
        assertEquals(listOf(Candidate("שדרת הדוגמה","25","עיר בדיקה")),
            AddressParser.parse("במרכז הדוגמה, שדרת הדוגמה 25, עיר בדיקה, ישראל"))
        assertTrue(AddressParser.parse("במרכז הדוגמה, עיר בדיקה, ישראל").all { it.streetOnly })
        for(raw in listOf(
            "שדרת הבדיקה 27, שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "במרכז הדוגמה, שדרת הדוגמה, עיר בדיקה, ישראל",
            "במרכז הדוגמה, שדרת הדוגמה 25, עיר בדיקה")) assertTrue(raw,AddressParser.parse(raw).isEmpty())
    }
    @Test fun interpolatedStreetPositionCanDecideAndIsMarkedInTheJournal() {
        val approx=GeocodeDiagnostic(GeocodeStatus.INTERPOLATED)
        val near=Filter(Maps(there,420.0),{true},{close},{ approx }).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NEAR,near.why); assertEquals("מיקום מקורב לאורך הרחוב",near.code)
        val far=Filter(Maps(there,900.0),{true},{close},{ approx }).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.FAR,far.why); assertFalse(far.forward); assertEquals("מיקום מקורב לאורך הרחוב",far.code)
        val zone=Filter(Maps(there,900.0),{true},{error("zone hit needs no location")},{ approx })
            .decide(input,emptyList(),listOf(Zone("בית",square)),10,Deadline({0}))
        assertEquals(Why.ZONE,zone.why); assertEquals("מיקום מקורב לאורך הרחוב",zone.code)
        val exact=Filter(Maps(there,420.0),{true},{close},{ GeocodeDiagnostic(GeocodeStatus.EXACT) })
            .decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NEAR,exact.why); assertNull(exact.code)
    }
    @Test fun placeDecisionReportsOnlyTheGeocodeCategoryNeverTheAddress() {
        val diag=GeocodeDiagnostic(GeocodeStatus.COMPONENT,listOf(GeocodeIssue(GeocodeField.NUMBER,false)))
        val d=Filter(Maps(there).also { it.exact=false },{true},{close},{ diag }).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.PLACE,d.why); assertEquals("פרט לא תואם: מספר בית",d.code)
        assertEquals(Why.PLACE.label,d.reason)
        assertFalse(d.code!!.contains("אלמוני")); assertFalse(d.code!!.contains("10"))
        val silent=Filter(Maps(there).also { it.exact=false },{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.PLACE,silent.why); assertNull(silent.code)
        assertEquals("התאמה חלקית",GeocodeDiagnostic(GeocodeStatus.PARTIAL).code)
        assertEquals("לא נמצאה כתובת",GeocodeDiagnostic(GeocodeStatus.ZERO).code)
    }
    @Test fun aStreetWithoutHouseNumberIsFilteredByDriveTimeToItsClosestPart() {
        val text="בשדרת הדוגמה, עיר בדיקה, ישראל"
        val parsed=AddressParser.parse(text)
        assertTrue(parsed.isNotEmpty()); assertTrue(parsed.all { it.streetOnly && it.number.isEmpty() })
        assertEquals("שדרת הדוגמה",parsed.first().street)
        assertTrue(AddressParser.parse("בשדרת הדוגמה 8, עיר בדיקה, ישראל").none { it.streetOnly })
        val nearArea=StreetArea(there,1.80,1.76,2.24,2.20)
        val farArea=StreetArea(Point(3.0,3.0),3.01,2.99,3.01,2.99)
        fun maps(area: StreetArea?,vararg routes: Double?)=object: MapProvider {
            val calls=mutableListOf<String>()
            override fun locate(candidates:List<Candidate>,limit:Deadline):Pair<Candidate,Point>?=error("must not look for a house number")
            override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double? { calls+="route"; return routes.firstOrNull() }
            override fun streetArea(candidates:List<Candidate>,limit:Deadline)=area?.let { calls+="street"; candidates.first() to it }
        }
        fun decide(m: MapProvider,zones: List<Zone> = emptyList())=Filter(m,{true},{close}).decide(Alert("פנצ'ר",text),emptyList(),zones,10,Deadline({0}))
        val near=decide(maps(nearArea,420.0))
        assertEquals(Why.STREET_NEAR,near.why); assertTrue(near.forward); assertEquals(420.0,near.seconds)
        assertEquals("רחוב בטווח",near.forwardSource(false)); assertNull(near.destination)
        val far=decide(maps(nearArea,661.0))
        assertEquals(Why.STREET_FAR,far.why); assertFalse(far.forward); assertEquals("מצב ניסיון",far.forwardSource(true))
        assertEquals(Why.STREET_NEAR,decide(maps(nearArea,660.0)).why)
        // No drive time, no street bounds, no fresh location and an urgent word never depend on the street.
        assertEquals(Why.ROUTE,decide(maps(nearArea)).why)
        assertEquals(Why.PLACE,decide(maps(null)).why)
        assertEquals(Why.LOCATION,Filter(maps(nearArea,420.0),{true},{null}).decide(Alert("פנצ'ר",text),emptyList(),emptyList(),10,Deadline({0})).why)
        assertEquals(Why.WORD,Filter(maps(nearArea,900.0),{true},{close}).decide(Alert("ילד לכוד",text),listOf("ילד"),emptyList(),10,Deadline({0})).why)
        // A drawn area no longer pulls a street-only alert in: drive time alone decides, so a main road that
        // only touches the polygon stays out when the whole street is beyond the limit.
        val nearZone=Zone("אזור דוגמה",listOf(Point(1.76,2.20),Point(1.76,2.24),Point(1.80,2.24),Point(1.80,2.20)))
        val zoneMaps=maps(nearArea,900.0)
        assertEquals(Why.STREET_FAR,decide(zoneMaps,listOf(nearZone)).why); assertEquals(listOf("street","route"),zoneMaps.calls)
        val zoneNearMaps=maps(nearArea,420.0)
        assertEquals(Why.STREET_NEAR,decide(zoneNearMaps,listOf(nearZone)).why); assertEquals(listOf("street","route"),zoneNearMaps.calls)
        val airMaps=maps(farArea,900.0)
        assertEquals(Why.STREET_FAR,decide(airMaps).why); assertEquals(listOf("street"),airMaps.calls)
    }
    @Test fun aListedMainRoadWithoutANumberIsAlwaysFilteredAndUrgentWordsStillPass() {
        val text="בדרך הדוגמה, עיר בדיקה, ישראל"
        val area=StreetArea(there,1.80,1.76,2.24,2.20)
        fun streetMaps()=object: MapProvider {
            val calls=mutableListOf<String>()
            override fun locate(candidates:List<Candidate>,limit:Deadline):Pair<Candidate,Point>?=error("no house number expected")
            override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double? { calls+="route"; return 300.0 }
            override fun streetArea(candidates:List<Candidate>,limit:Deadline):Pair<Candidate,StreetArea>? { calls+="street"; return candidates.first() to area }
        }
        fun decide(m: MapProvider,text: String,words: List<String> = emptyList(),roads: List<String>,title: String="פנצ'ר")=
            Filter(m,{true},{close}).decide(Alert(title,text),words,emptyList(),10,Deadline({0}),mainRoads=roads)
        val m=streetMaps()
        val filtered=decide(m,text,roads=listOf("הדוגמה"))
        assertEquals(Why.MAIN_ROAD,filtered.why); assertFalse(filtered.forward); assertTrue(m.calls.isEmpty())
        // The road-type word and the street prefix do not matter.
        assertEquals(Why.MAIN_ROAD,decide(streetMaps(),text,roads=listOf("רחוב הדוגמה")).why)
        assertEquals(Why.MAIN_ROAD,decide(streetMaps(),text,roads=listOf("דרך הדוגמה")).why)
        // A different road, an urgent word and a house number on the same road are unaffected.
        assertEquals(Why.STREET_NEAR,decide(streetMaps(),text,roads=listOf("רחוב אחר")).why)
        assertEquals(Why.WORD,decide(streetMaps(),text,words=listOf("ילד"),roads=listOf("הדוגמה"),title="ילד לכוד").why)
        assertEquals(Why.NEAR,decide(Maps(there),"בדרך הדוגמה 8, עיר בדיקה, ישראל",roads=listOf("הדוגמה")).why)
        // No list at all keeps the old behaviour.
        assertEquals(Why.STREET_NEAR,decide(streetMaps(),text,roads=emptyList()).why)
    }
    @Test fun whiteAndBlackListsDecideBeforeAnyGoogleCall() {
        val alert=Alert("פנצ'ר","בדרך הדוגמה 8, עיר בדיקה, ישראל")
        val m=Maps(there)
        fun decide(words: List<String> = emptyList(),white: List<String> = emptyList(),black: List<String> = emptyList(),quiet: Boolean = false)=
            Filter(m,{true},{close}).decide(alert,words,emptyList(),10,Deadline({0}),quiet=quiet,white=white,black=black)
        val both=decide(white=listOf("הדוגמה"),black=listOf("הדוגמה"))
        assertEquals(Why.WHITE,both.why); assertTrue(both.forward); assertTrue(m.calls.isEmpty())
        val only=decide(black=listOf("הדוגמה"))
        assertEquals(Why.BLACK,only.why); assertFalse(only.forward); assertTrue(m.calls.isEmpty())
        assertEquals("הדוגמה",only.detail)
        // An urgent word passes even when the black list matches.
        assertEquals(Why.WORD,Filter(m,{true},{close}).decide(Alert("ילד לכוד","בדרך הדוגמה 8, עיר בדיקה, ישראל"),
            listOf("ילד"),emptyList(),10,Deadline({0}),black=listOf("הדוגמה")).why)
        // Quiet hours still pass only urgent words, so white does not override them.
        assertEquals(Why.QUIET,decide(white=listOf("הדוגמה"),quiet=true).why)
        // Case and repeated spaces do not matter, and a miss falls through to the normal path.
        assertEquals(Why.BLACK,decide(black=listOf("  הדוגמה  ")).why)
        assertEquals(Why.NEAR,decide(black=listOf("רחוב אחר")).why)
    }
    @Test fun quietHoursPassOnlyUrgentWordsAndSkipTheProvider() {
        assertTrue(quietAt(true,23*60,6*60+30,2*60)); assertTrue(quietAt(true,23*60,6*60+30,23*60))
        assertFalse(quietAt(true,23*60,6*60+30,6*60+30)); assertFalse(quietAt(true,23*60,6*60+30,12*60))
        assertTrue(quietAt(true,8*60,12*60,9*60)); assertFalse(quietAt(true,8*60,12*60,12*60))
        assertFalse(quietAt(false,8*60,12*60,9*60)); assertFalse(quietAt(true,10*60,10*60,10*60))
        val maps=Maps(there); val filter=Filter(maps,{true},{close})
        val quiet=filter.decide(input,emptyList(),emptyList(),10,Deadline({0}),quiet=true)
        assertEquals(Why.QUIET,quiet.why); assertFalse(quiet.forward); assertTrue(maps.calls.isEmpty())
        assertEquals("מצב ניסיון",quiet.forwardSource(true)); assertNull(quiet.forwardSource(false))
        val urgent=filter.decide(Alert("ילד לכוד",input.text),listOf("ילד"),emptyList(),10,Deadline({0}),quiet=true)
        assertEquals(Why.WORD,urgent.why); assertTrue(urgent.forward); assertTrue(maps.calls.isEmpty())
        assertEquals(Why.NEAR,filter.decide(input,emptyList(),emptyList(),10,Deadline({0}),quiet=false).why)
    }
    @Test fun polygonBoundaryConcavityAndInvalidShapes() {
        assertTrue(Geometry.valid(square)); assertTrue(Geometry.contains(square,there)); assertTrue(Geometry.contains(square,square[1]))
        assertTrue(Geometry.contains(square,Point(1.77,2.22))); assertFalse(Geometry.contains(square,Point(1.76,2.22)))
        val concave=listOf(Point(0.0,0.0),Point(0.0,4.0),Point(2.0,2.0),Point(4.0,4.0),Point(4.0,0.0))
        assertTrue(Geometry.valid(concave)); assertFalse(Geometry.contains(concave,Point(2.0,3.0))); assertTrue(Geometry.contains(concave,Point(2.0,1.0)))
        assertFalse(Geometry.valid(listOf(square[0],square[2],square[1],square[3])))
        assertFalse(Geometry.valid(listOf(Point(1.0,1.0),Point(2.0,2.0),Point(3.0,3.0))))
    }
    @Test fun urgentWinsBeforeLocationOrNetworkAndMatchesTitleAndFullText() {
        val m=Maps(there); val f=Filter(m,{ error("must not check network") },{ error("must not read location") })
        for(a in listOf(Alert("ילד במצוקה",""),Alert("דלת","ברכב ננעלו וילדים לכודים"),Alert("אירוע","תִינוֹק ברכב"),Alert("אירוע","פעוטה"))) {
            assertEquals(Why.WORD,f.decide(a,Filter.defaultWords,emptyList(),10,Deadline({0})).why)
        }
        assertNull(Filter.urgent(Alert("אירוע","ילדותי"),Filter.defaultWords)); assertTrue(m.calls.isEmpty())
    }
    @Test fun polygonWinsBeforeAirAndRoutingWithoutOrigin() {
        val m=Maps(there); val f=Filter(m,{true},{error("no location query in zone")})
        val d=f.decide(input,emptyList(),listOf(Zone("בית",square)),10,Deadline({0}))
        assertEquals(Why.ZONE,d.why)
        assertEquals("בית",d.forwardSource(false)); assertNull(d.seconds)
        assertEquals(listOf("geo"),m.calls)
    }
    @Test fun forwardLabelReportsTheRuleThatActuallyCausedForwarding() {
        assertEquals("זמן נסיעה",Decision(Why.NEAR).forwardSource(false))
        assertEquals("אזור סינתטי",Decision(Why.ZONE,detail="אזור סינתטי").forwardSource(false))
        assertEquals("מילת חירום",Decision(Why.WORD,detail="דחוף").forwardSource(false))
        assertEquals("לא ידוע",Decision(Why.PLACE).forwardSource(false))
        assertEquals("מצב ניסיון",Decision(Why.FAR).forwardSource(true))
        assertNull(Decision(Why.FAR).forwardSource(false))
        assertEquals("זמן נסיעה",Decision(Why.NEAR).forwardSource(true))
    }
    @Test fun airSkipOnlyAfterGeocodingAndFreshOrigin() {
        val m=Maps(there); val f=Filter(m,{true},{Fix(Point(2.801,2.988),18.0,5.0)})
        val d=f.decide(input,emptyList(),emptyList(),10,Deadline({0})); assertEquals(Why.AIR,d.why); assertFalse(d.forward)
        assertEquals(listOf("geo"),m.calls)
    }
    @Test fun allowAtThresholdAndRejectAboveIt() {
        val m=Maps(there,600.0); val f=Filter(m,{true},{close})
        fun decision()=f.decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NEAR,decision().why); m.seconds=600.001; assertEquals(Why.FAR,decision().why)
        assertEquals(listOf("geo","route","geo","route"),m.calls)
    }
    @Test fun noInternetNoGeocode() {
        val m=Maps(there);val d=Filter(m,{false},{error("offline")}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NETWORK,d.why); assertTrue(d.forward); assertTrue(m.calls.isEmpty())
    }
    @Test fun unmatchedAndInvalidGeocodes() {
        val m=Maps(there); m.exact=false
        assertEquals(Why.PLACE,Filter(m,{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0})).why)
        assertEquals(Why.PLACE,Filter(Maps(Point(Double.NaN,0.0)),{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0})).why)
        assertEquals(listOf("geo"),m.calls)
    }
    @Test fun staleApproximateMissingAndImpossibleOriginAlwaysForward() {
        for(fix in listOf(null,close.copy(ageSec=30.1),close.copy(accuracyM=100.1),close.copy(ageSec=-1.0),close.copy(accuracyM=Double.NaN),close.copy(point=Point(-99.0,2.0)))) {
            val m=Maps(there); val d=Filter(m,{true},{fix}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
            assertEquals(Why.LOCATION,d.why);assertTrue(d.forward);assertEquals(listOf("geo"),m.calls)
        }
    }
    @Test fun allTypedProviderFailuresForwardAtBothStages() {
        for(reason in listOf(Why.NETWORK,Why.SERVICE,Why.KEY,Why.QUOTA,Why.TIME)) for(stage in 0..1) {
            val m=Maps(there); if(stage==0) m.geo={throw GeoFailure(reason)} else m.route={throw GeoFailure(reason)}
            val d=Filter(m,{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
            assertEquals(reason,d.why);assertTrue(d.forward)
        }
    }
    @Test fun lateResultCannotReject() {
        var time=0L
        val m=Maps(there,1000.0); m.route={time+=15_001}
        val d=Filter(m,{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({time}))
        assertEquals(Why.TIME,d.why);assertTrue(d.forward)
    }
    @Test fun noRouteMalformedDurationAndUnexpectedException() {
        for(time in listOf(null,Double.NaN,-10.0,Double.POSITIVE_INFINITY)) {
            val m=Maps(there,time)
            val d=Filter(m,{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
            assertEquals(Why.ROUTE,d.why);assertTrue(d.forward)
        }
        val m=Maps(there); m.route={error("unexpected")}
        val d=Filter(m,{true},{close}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.ERROR,d.why);assertTrue(d.forward)
    }
    @Test fun unreliableNearCutoffUsesRoutingNotAirReject() {
        val m=Maps(there); val point=Point(there.lat+20.2/111.195,there.lon)
        val d=Filter(m,{true},{Fix(point,70.0,5.0)}).decide(input,emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NEAR,d.why);assertEquals(listOf("geo","route"),m.calls)
    }
}
