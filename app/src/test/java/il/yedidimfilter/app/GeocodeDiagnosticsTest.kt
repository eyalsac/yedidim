package il.yedidimfilter.app

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29])
class GeocodeDiagnosticsTest {
    private val c=Candidate("שדרת הדוגמה","25","עיר בדיקה")
    private val full="רחוב שדרת הדוגמה 25, עיר בדיקה, ישראל"
    private val p=Point(31.0,34.0)
    private fun component(long:String,short:String,type:String)=JSONObject().put("long_name",long).put("short_name",short).put("types",JSONArray().put(type))
    private fun fixture(kind:String="ROOFTOP", partial:Boolean=false, city:String=c.city, number:String=c.number, country:String="IL", lat:Double=p.lat)=
        JSONObject().put("partial_match",partial)
            .put("geometry",JSONObject().put("location_type",kind).put("location",JSONObject().put("lat",lat).put("lng",p.lon)))
            .put("address_components",JSONArray().put(component(c.street,c.street,"route")).put(component(number,number,"street_number"))
                .put(component(city,city,"locality")).put(component("ישראל",country,"country")))
    private fun ok(vararg items: JSONObject)=JSONObject().put("status","OK").put("results",JSONArray().apply { items.forEach { put(it) } })
    @Test fun v3RequestSpecifiesCountryExactlyOnceWithoutChangingTestInput() {
        assertEquals(c,AddressParser.parse(full).single())
        assertTrue(AddressParser.parse("שדרת הדוגמה 25, עיר בדיקה").isEmpty())
        val uri=Uri.parse(GoogleMaps.geocodeUrl(c,"fixture-key-not-real"))
        assertEquals("https",uri.scheme)
        assertEquals("maps.googleapis.com",uri.host)
        assertEquals("/maps/api/geocode/json",uri.path)
        assertEquals("he",uri.getQueryParameter("language"))
        assertEquals(listOf("country:IL"),uri.getQueryParameters("components"))
        assertEquals("שדרת הדוגמה 25, עיר בדיקה",uri.getQueryParameter("address")!!.replace('+',' '))
        assertEquals(setOf("language","components","address","key"),uri.queryParameterNames)
    }
    @Test fun googleResponseStillRequiresOneDistinctStrictHebrewMatch() {
        for((obj,expected) in listOf(
            JSONObject().put("status","ZERO_RESULTS") to GeocodeStatus.ZERO,
            ok() to GeocodeStatus.EMPTY,
            ok(fixture(partial=true)) to GeocodeStatus.PARTIAL,
            ok(fixture(kind="APPROXIMATE")) to GeocodeStatus.NOT_ROOFTOP,
            ok(fixture(city="עיר אחרת")) to GeocodeStatus.COMPONENT,
            ok(fixture(number="25א")) to GeocodeStatus.COMPONENT,
            ok(fixture(country="US")) to GeocodeStatus.COMPONENT,
            ok(fixture(lat=91.0)) to GeocodeStatus.COORDINATES,
            ok(fixture(),fixture(lat=31.001)) to GeocodeStatus.MULTIPLE)) {
            val result=GoogleMaps.response(obj,c)
            assertEquals(expected,result.status); assertNull(result.point)
            val d=runFilter { GoogleMaps.response(obj,it).point?.let { p -> it to p } }
            assertEquals(Why.PLACE,d.why); assertTrue(d.forward); assertNull(d.seconds)
        }
        assertEquals(GeocodeCheck(GeocodeStatus.EXACT,p),GoogleMaps.response(ok(fixture(),fixture(),fixture(partial=true)),c))
    }
    @Test fun diagnosticDistinguishesMissingFromMismatchWithoutCopyingValues() {
        val result=fixture(city="עיר אחרת",number="25א")
        result.getJSONArray("address_components").remove(0)
        val check=GoogleMaps.response(ok(result),c)
        assertEquals(GeocodeStatus.COMPONENT,check.status)
        assertNull(check.point)
        assertEquals(listOf(GeocodeIssue(GeocodeField.STREET,true),GeocodeIssue(GeocodeField.NUMBER,false),
            GeocodeIssue(GeocodeField.CITY,false)),check.issues)
        for(value in listOf(c.street,"25א","עיר אחרת","31.0","34.0")) assertFalse(check.diagnostic.label.contains(value))
        val noComponents=fixture().apply { remove("address_components") }
        assertEquals(GeocodeField.entries.map { GeocodeIssue(it,true) },GoogleMaps.response(ok(noComponents),c).issues)
        val oneMismatch=fixture(country="US")
        assertEquals(listOf(GeocodeIssue(GeocodeField.COUNTRY,false)),GoogleMaps.response(ok(result,oneMismatch),c).issues)
        assertEquals(GeocodeStatus.PARTIAL,GoogleMaps.response(ok(result.put("partial_match",true)),c).status)
    }
    @Test fun houseNumberSeparatorsAreNotDiscardedAndACompactShortNameCannotOverrideTheFullNumber() {
        val plain=c.copy(number="12345")
        for(different in listOf("12/345","12-345","12–345","12 345")) {
            val result=fixture(number=different)
            result.getJSONArray("address_components").put(1,component(different,plain.number,"street_number"))
            val check=GoogleMaps.response(ok(result),plain)
            assertEquals(listOf(GeocodeIssue(GeocodeField.NUMBER,false)),check.issues)
            assertNull(check.point)
            val maps=object: MapProvider {
                override fun locate(candidates:List<Candidate>,limit:Deadline)=
                    GoogleMaps.response(ok(result),candidates.single()).point?.let { candidates.single() to it }
                override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double?=error("must not calculate a route")
            }
            val d=Filter(maps,{true},{error("must not get origin")}).decide(
                Alert("פנצ׳ר","${plain.street} ${plain.number}, ${plain.city}, ישראל"),emptyList(),emptyList(),10,Deadline({0}))
            assertEquals(Why.PLACE,d.why); assertTrue(d.forward); assertNull(d.seconds)
        }
        assertEquals(p,GoogleMaps.response(ok(fixture(number="12345")),plain).point)
        assertEquals(p,GoogleMaps.response(ok(fixture(number="12 / 345")),c.copy(number="12/345")).point)
        assertEquals(p,GoogleMaps.response(ok(fixture(number="12–345")),c.copy(number="12-345")).point)
        val withShortOnly=fixture().apply { getJSONArray("address_components").put(1,component("",plain.number,"street_number")) }
        assertEquals(p,GoogleMaps.response(ok(withShortOnly),plain).point)
    }
    @Test fun intersectionRequiresOneExactPointAndTwoSeparateRouteComponents() {
        val c=Candidate("בדוגמה","","עיר בדיקה",crossStreet="ניסוי בדיקה")
        fun cross(kind:String="GEOMETRIC_CENTER",type:String="intersection",first:String="דוגמה",
                  second:String="ניסוי בדיקה", city:String=c.city, country:String="IL", partial:Boolean=false,
                  lat:Double=p.lat,placeId:String="fixture")=fixture(kind,partial,city,country=country,lat=lat)
            .put("types",JSONArray().put(type)).put("place_id",placeId)
            .put("address_components",JSONArray().put(component(second,second,"route"))
                .put(component(city,city,"locality")).put(component(first,first,"route")).put(component("ישראל",country,"country")))
        val uri=Uri.parse(GoogleMaps.geocodeUrl(c,"fixture-key-not-real"))
        assertEquals("בדוגמה & ניסוי בדיקה, עיר בדיקה",uri.getQueryParameter("address")!!.replace('+',' '))
        assertEquals("country:IL",uri.getQueryParameter("components"))
        for(o in listOf(cross(),cross(kind="ROOFTOP"),cross(first="בדוגמה"))) {
            assertEquals(GeocodeCheck(GeocodeStatus.CROSSING_EXACT,p),GoogleMaps.response(ok(o),c))
        }
        assertEquals(p,GoogleMaps.response(ok(cross(),cross()),c).point)
        for(obj in listOf(cross(type="route"),cross(partial=true),cross(first="דוגמה אחרת"),cross(second="דוגמה"),
            cross(kind="RANGE_INTERPOLATED"),cross(kind="APPROXIMATE"),cross(city="עיר אחרת"),cross(country="US"),
            cross(lat=91.0),cross().apply { getJSONArray("address_components").remove(0) },
            cross().apply { getJSONArray("address_components").put(component("נוסף","נוסף","route")) },
            cross().apply { getJSONArray("address_components").put(component("25","25","street_number")) },
            cross().apply { getJSONArray("types").put("route") })) {
            assertNull(GoogleMaps.response(ok(obj),c).point)
        }
        assertEquals(GeocodeStatus.MULTIPLE,GoogleMaps.response(ok(cross(),cross(lat=31.001)),c).status)
        assertEquals(GeocodeStatus.MULTIPLE,GoogleMaps.response(ok(cross(),cross(placeId="different")),c).status)
    }
    @Test fun interpolatedStreetPositionDecidesOnlyWithExactComponentsAndIsMarked() {
        val check=GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED")),c)
        assertEquals(GeocodeCheck(GeocodeStatus.INTERPOLATED,p),check)
        assertEquals("מיקום מקורב לאורך הרחוב",check.diagnostic.code)
        assertEquals(p,GoogleMaps.exact(fixture(kind="RANGE_INTERPOLATED"),c))
        // Anything looser, mismatched or ambiguous still fails open.
        assertEquals(GeocodeStatus.NOT_ROOFTOP,GoogleMaps.response(ok(fixture(kind="APPROXIMATE")),c).status)
        assertNull(GoogleMaps.exact(fixture(kind="APPROXIMATE"),c))
        assertEquals(GeocodeStatus.COMPONENT,GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED",number="25א")),c).status)
        assertEquals(GeocodeStatus.COMPONENT,GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED",city="עיר אחרת")),c).status)
        assertEquals(GeocodeStatus.PARTIAL,GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED",partial=true)),c).status)
        assertNull(GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED").apply { remove("address_components") }),c).point)
        assertEquals(GeocodeStatus.MULTIPLE,GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED"),fixture(kind="RANGE_INTERPOLATED",lat=31.002)),c).status)
        // A building-precision result always wins over an interpolated one.
        assertEquals(GeocodeCheck(GeocodeStatus.EXACT,p),GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED"),fixture()),c))
        val maps=object: MapProvider {
            override fun locate(candidates:List<Candidate>,limit:Deadline)=
                GoogleMaps.response(ok(fixture(kind="RANGE_INTERPOLATED")),candidates.first()).point?.let { candidates.first() to it }
            override fun drivingSeconds(from:Point,to:Point,limit:Deadline)=420.0
        }
        val d=Filter(maps,{true},{Fix(Point(31.001,34.001),5.0,0.0)},{ check.diagnostic })
            .decide(Alert("פנצ׳ר",full),emptyList(),emptyList(),10,Deadline({0}))
        assertEquals(Why.NEAR,d.why); assertEquals(420.0,d.seconds); assertEquals("מיקום מקורב לאורך הרחוב",d.code)
    }
    @Test fun streetOnlyLookupNeedsOneRouteWithBoundsAndMatchingComponents() {
        val c=Candidate("שדרת הדוגמה","","עיר בדיקה",streetOnly=true)
        fun bounds(n:Double=1.80,s:Double=1.76,e:Double=2.24,w:Double=2.20)=JSONObject()
            .put("northeast",JSONObject().put("lat",n).put("lng",e)).put("southwest",JSONObject().put("lat",s).put("lng",w))
        fun street(types:List<String> = listOf("route"), city:String=c.city, country:String="IL", partial:Boolean=false,
                   box:JSONObject?=bounds(), name:String=c.street)=JSONObject()
            .put("types",JSONArray().apply { types.forEach { put(it) } })
            .put("partial_match",partial)
            .put("address_components",JSONArray().put(component(name,name,"route")).put(component(city,city,"locality"))
                .put(component("ישראל",country,"country")))
            .apply { box?.let { put("geometry",JSONObject().put("bounds",it)) } }
        val check=GoogleMaps.streetCheck(ok(street()),c)
        assertEquals(GeocodeStatus.EXACT,check.status)
        assertEquals(StreetArea(Point(1.78,2.22),1.80,1.76,2.24,2.20),check.area)
        assertEquals(Point(1.78,2.20),check.area!!.nearestTo(Point(1.78,1.00)))
        assertEquals(GeocodeStatus.NOT_ROOFTOP,GoogleMaps.streetCheck(ok(street(types=listOf("neighborhood","political"))),c).status)
        assertEquals(GeocodeStatus.COMPONENT,GoogleMaps.streetCheck(ok(street(city="עיר אחרת")),c).status)
        assertEquals(GeocodeStatus.COMPONENT,GoogleMaps.streetCheck(ok(street(name="רחוב אחר")),c).status)
        assertEquals(GeocodeStatus.PARTIAL,GoogleMaps.streetCheck(ok(street(partial=true)),c).status)
        assertEquals(GeocodeStatus.NOT_ROOFTOP,GoogleMaps.streetCheck(ok(street(box=null)),c).status)
        assertEquals(GeocodeStatus.MULTIPLE,GoogleMaps.streetCheck(ok(street(),street(box=bounds(3.0,2.9,3.2,3.1))),c).status)
        assertNull(GoogleMaps.streetCheck(JSONObject().put("status","ZERO_RESULTS"),c).area)
        assertEquals("שדרת הדוגמה, עיר בדיקה",c.query)
    }
    @Test fun providerDenialRemainsAKeyFailureAndNeverProvidesEta() {
        for(code in listOf(401,403)) assertEquals(Why.KEY,assertThrows(GeoFailure::class.java) { GoogleMaps.requireOkHttp(code) }.why)
        val d=runFilter { GoogleMaps.response(JSONObject().put("status","REQUEST_DENIED"),it).point?.let { p -> it to p } }
        assertEquals(Why.KEY,d.why); assertTrue(d.forward); assertNull(d.seconds)
        assertEquals(Why.QUOTA,assertThrows(GeoFailure::class.java) { GoogleMaps.requireOkHttp(429) }.why)
    }
    @Test fun routeFallbackAndMissingDurationFailOpenSilentlyWithoutFakeEta() {
        val route=JSONObject().put("routes",JSONArray().put(JSONObject().put("duration","180.25s")))
        assertEquals(180.25,GoogleMaps.trafficDuration(route))
        val fallback=JSONObject(route.toString()).put("fallbackInfo",JSONObject().put("routingMode","FALLBACK_TRAFFIC_UNAWARE"))
        for(json in listOf(fallback,JSONObject(),JSONObject().put("routes",JSONArray().put(JSONObject().put("duration","NaNs"))))) {
            val maps=object: MapProvider {
                override fun locate(candidates: List<Candidate>,limit: Deadline)=candidates.single() to p
                override fun drivingSeconds(from: Point,to: Point,limit: Deadline)=GoogleMaps.trafficDuration(json)
            }
            val d=filter(maps)
            assertEquals(Why.ROUTE,d.why); assertTrue(d.forward); assertNull(d.seconds)
        }
    }
    private fun runFilter(locate: (Candidate)->Pair<Candidate,Point>?)=filter(object: MapProvider {
        override fun locate(candidates:List<Candidate>,limit:Deadline) = locate(candidates.single())
        override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double? = error("must not calculate a route")
    })
    private fun filter(maps:MapProvider)=Filter(maps,{true},{Fix(Point(31.001,34.001),5.0,0.0)})
        .decide(Alert("פנצ׳ר",full),emptyList(),emptyList(),10,Deadline({0}))
}
