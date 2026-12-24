package il.yedidimfilter.app

import org.junit.Test
import org.junit.Assert.*

class FilterTest {
    private val input=Alert("פנצ'ר","באלמוני 10, עיר בדיקה, ישראל. פרטים סינתטיים")
    private val there=Point(1.78,2.22)
    private val close=Fix(Point(1.779,2.223),12.0,1.0)
    private val square=listOf(Point(1.77,2.21),Point(1.77,2.23),Point(1.79,2.23),Point(1.79,2.21))
    private class Maps(var point: Point, var seconds: Double? = 420.0): MapProvider {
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
        listOf("יפו, עיר בדיקה, ישראל", "הודעה בלבד", "יפו 14, עיר בדיקה, ישראל. יפו 15, עיר בדיקה, ישראל", "עיר בדיקה, ישראל").forEach {
            assertTrue(it,AddressParser.parse(it).isEmpty())
        }
    }
    @Test fun namedVenueAliasDoesNotObscureACompleteStreetAddress() {
        val destination=Candidate("שדרת הדוגמה","25","עיר בדיקה")
        val withVenue="במרכז הדוגמה (אולם הבדיקה), שדרת הדוגמה 25, עיר בדיקה, ישראל. פרטים סינתטיים"
        assertEquals(listOf(destination),AddressParser.parse(withVenue))
        for(input in listOf(
            "במרכז הדוגמה, שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "במרכז הדוגמה (אולם הבדיקה, שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "שדרת הבדיקה 27 (אולם הבדיקה), שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "במרכז הדוגמה (אולם הבדיקה), שדרת הדוגמה, עיר בדיקה, ישראל",
            "במרכז הדוגמה (אולם הבדיקה), חצר הבדיקה, שדרת הדוגמה 25, עיר בדיקה, ישראל",
            "$withVenue. שדרת הדוגמה 27, עיר בדיקה, ישראל"
        )) assertTrue(input,AddressParser.parse(input).isEmpty())
        val maps=Maps(there)
        val filter=Filter(maps,{true},{close})
        assertEquals(Why.NEAR,filter.decide(Alert("שינוע",withVenue),emptyList(),emptyList(),10,Deadline({0})).why)
        assertEquals(listOf("geo","route"),maps.calls)
        maps.calls.clear()
        assertEquals(Why.ADDRESS,filter.decide(Alert("שינוע","במרכז הדוגמה (אולם הבדיקה), עיר בדיקה, ישראל"),
            emptyList(),emptyList(),10,Deadline({0})).why)
        assertTrue(maps.calls.isEmpty())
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
        assertEquals(Why.ZONE,f.decide(input,emptyList(),listOf(Zone("בית",square)),10,Deadline({0})).why)
        assertEquals(listOf("geo"),m.calls)
    }
    @Test fun driveTimeOffStillChecksZonesAndNeverGetsOriginOrRunsRoutes() {
        val words=listOf("דחוף")
        val zones=listOf(Zone("אזור סינתטי",square))
        val maps=Maps(there)
        maps.route={error("must not get a route")}
        val f=Filter(maps,{true},{error("must not get origin")})
        fun decision(a: Alert=input)=f.decide(a,words,zones,10,Deadline({0}),driveTime=false)
        assertEquals(Why.ZONE,decision().why)
        maps.point=Point(1.70,2.10)
        val outside=decision()
        assertEquals(Why.DRIVE_OFF,outside.why); assertTrue(outside.forward); assertNull(outside.seconds)
        maps.exact=false
        val unknown=decision()
        assertEquals(Why.PLACE,unknown.why); assertTrue(unknown.forward)
        assertEquals(Why.WORD,decision(Alert("דחוף",input.text)).why)
        assertEquals(listOf("geo","geo","geo"),maps.calls)
    }
    @Test fun forwardLabelReportsTheRuleThatActuallyCausedForwarding() {
        assertEquals("זמן נסיעה",Decision(Why.NEAR).forwardSource(false))
        assertEquals("אזור סינתטי",Decision(Why.ZONE,detail="אזור סינתטי").forwardSource(false))
        assertEquals("מילת חירום",Decision(Why.WORD,detail="דחוף").forwardSource(false))
        assertEquals("לא ידוע",Decision(Why.PLACE).forwardSource(false))
        assertEquals("לא ידוע",Decision(Why.DRIVE_OFF).forwardSource(false))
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
