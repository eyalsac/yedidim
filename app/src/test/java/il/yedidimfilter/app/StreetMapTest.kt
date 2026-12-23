package il.yedidimfilter.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class MapProjectionTest {
    private val map=MapFrame.frame(MapFrame.regionCenter,15,365,340)
    @Test fun worldAndScreenRoundTrip() {
        val center=map.center
        assertEquals(center.lat,map.at(182.5,170.0).lat,1e-11)
        assertEquals(center.lon,map.at(182.5,170.0).lon,1e-11)
        val corners=listOf(PairXY(0.0,0.0),PairXY(365.0,340.0),PairXY(33.0,197.0))
        corners.forEach { p ->
            val plot=map.pixel(map.at(p.x,p.y))
            assertEquals(p.x,plot.x,1e-6); assertEquals(p.y,plot.y,1e-6)
        }
    }
    @Test fun pinchAnchorsOnTheSameCoordinate() {
        val point=map.at(88.0,113.5)
        val enlarged=map.zoomAt(2,88.0,113.5)
        assertEquals(17,enlarged.zoom)
        assertEquals(point.lat,enlarged.at(88.0,113.5).lat,0.000001)
        assertEquals(point.lon,enlarged.at(88.0,113.5).lon,0.000001)
    }
    @Test fun panAndFitContainTheUserVertices() {
        val scrolled=map.panBy(86.0,-20.0)
        assertTrue(scrolled.center.lon<map.center.lon)
        assertTrue(scrolled.center.lat<map.center.lat)
        assertEquals(86.0+map.width/2.0,scrolled.pixel(map.center).x,0.02)
        val inputs=listOf(map.at(41.0,57.0),map.at(275.0,63.0),map.at(190.0,246.0))
        val fit=MapFrame.fit(inputs,320,340)
        assertTrue(inputs.map(fit::pixel).all { it.x in 0.0..320.0 && it.y in 0.0..340.0 })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],qualifiers="he-rIL-w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StreetMapTest {
    @Test fun requestIsASeparateGoogleRoadmapWithNoPolygonCoordinates() {
        val f=MapFrame.frame(MapFrame.regionCenter,14,287,340)
        val url=StaticGoogleLayer.requestUri(f,"fixture_only_key")
        assertEquals("https",url.scheme); assertEquals("maps.googleapis.com",url.host)
        assertEquals("/maps/api/staticmap",url.path); assertEquals("he",url.getQueryParameter("language"))
        assertEquals("roadmap",url.getQueryParameter("maptype")); assertEquals("287x340",url.getQueryParameter("size"))
        assertEquals("2",url.getQueryParameter("scale")); assertEquals("fixture_only_key",url.getQueryParameter("key"))
        assertFalse(url.queryParameterNames.contains("path")); assertFalse(url.queryParameterNames.contains("markers"))
    }
    @Test fun rendersImageAndUserVerticesAndNeverPlacesOnPendingOrOnTheAttributionBand() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val seen=AtomicReference<MapFrame>(); val count=AtomicInteger()
        val testLayer=StreetLayer { camera ->
            count.incrementAndGet(); seen.set(camera)
            MapImage(MapStatus.READY,fixture(camera))
        }
        val view=ZoneMapView(a,emptyList(),emptyList(),testLayer,true)
        a.setContentView(view); size(view)
        click(view,100f,105f)
        assertTrue(view.points.isEmpty())
        waitFor { view.isLoaded() }
        val f=seen.get() ?: error("no frame")
        val clicks=listOf(162f to 192f,525f to 205f,444f to 510f)
        clicks.forEach { (x,y) -> click(view,x,y) }
        assertEquals(3,view.points.size); assertTrue(Geometry.valid(view.points))
        val expected=f.at(162.0*f.width/view.width,192.0*f.height/view.height)
        assertEquals(expected.lat,view.points.first().lat,1e-8)
        assertEquals(expected.lon,view.points.first().lon,1e-8)
        click(view,250f,view.height-2f); assertEquals(3,view.points.size)
        renderFixture(view)
        view.beginNavigation(); view.zoom(1); view.zoom(1); click(view,285f,440f)
        assertEquals(1,count.get()); view.applyNavigation()
        assertEquals(3,view.points.size)
        waitFor { count.get()>=2 && seen.get().zoom==f.zoom+2 }
        assertEquals(2,count.get())
    }
    @Test fun noCredentialDoesNotUseLayerAndFailedRefreshKeepsPreviousProjection() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val reads=AtomicInteger(); val first=AtomicReference<MapFrame>()
        val provider=StreetLayer { camera ->
            if(reads.incrementAndGet()==1) { first.set(camera); MapImage(MapStatus.READY,fixture(camera)) } else MapImage(MapStatus.OFFLINE)
        }
        val none=ZoneMapView(a,emptyList(),emptyList(),provider,false)
        a.setContentView(none); size(none)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        click(none,370f,350f)
        assertEquals(0,reads.get()); assertTrue(none.points.isEmpty())
        val view=ZoneMapView(a,emptyList(),emptyList(),provider,true)
        val state=AtomicReference<MapStatus>(); view.onStatus={ state.set(it) }
        a.setContentView(view); size(view)
        waitFor { state.get()==MapStatus.READY }
        view.beginNavigation(); view.zoom(1); view.applyNavigation(); click(view,100f,120f); assertTrue(view.points.isEmpty())
        waitFor { state.get()==MapStatus.OFFLINE }
        click(view,110f,123f)
        val f=first.get()
        val expected=f.at(110.0*f.width/view.width,123.0*f.height/view.height)
        assertEquals(expected.lat,view.points.single().lat,1e-8)
        assertEquals(expected.lon,view.points.single().lon,1e-8)
    }
    @Test fun drawingAndQuotaDenialKeepLabeledRasterAndExactOldCoordinates() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val reads=AtomicInteger(); val first=AtomicReference<MapFrame>(); val status=AtomicReference<MapStatus>()
        val provider=StreetLayer { frame -> when(reads.incrementAndGet()) {
            1 -> { first.set(frame); MapImage(MapStatus.READY,fixture(frame)) }
            2 -> MapImage(MapStatus.PROVIDER_QUOTA)
            else -> MapImage(MapStatus.LOCAL_QUOTA)
        } }
        val layout=android.widget.LinearLayout(a).apply { orientation=android.widget.LinearLayout.VERTICAL }
        val banner=android.widget.TextView(a).apply { textSize=16f; setTextColor(android.graphics.Color.BLACK); setPadding(10,8,10,8); textDirection=View.TEXT_DIRECTION_RTL }
        val footer=android.widget.TextView(a).apply { textSize=16f; setTextColor(android.graphics.Color.BLACK); setPadding(10,8,10,8); textDirection=View.TEXT_DIRECTION_RTL }
        val view=ZoneMapView(a,emptyList(),emptyList(),provider,true)
        view.onStatus={ status.set(it); banner.text=it.text }
        view.changed={ footer.text="${view.points.size} נקודות · ניתן לשמור אזור" }
        layout.setBackgroundColor(android.graphics.Color.WHITE)
        layout.addView(banner,-1,106); layout.addView(view,-1,620); layout.addView(footer,-1,60)
        a.setContentView(layout)
        layout.measure(View.MeasureSpec.makeMeasureSpec(620,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(786,View.MeasureSpec.EXACTLY))
        layout.layout(0,0,620,786)
        waitFor { status.get()==MapStatus.READY }
        repeat(30) { click(view,160f,192f); view.undo() }
        val f=first.get()
        click(view,160f,192f); click(view,520f,207f); click(view,440f,505f)
        drag(view,160f,192f,206f,243f)
        drag(view,250f,275f,450f,306f) // moving empty space while drawing must not pan
        assertTrue(Geometry.valid(view.points))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertEquals(1,reads.get()); assertEquals(MapStatus.READY,status.get())
        val amended=f.at(206.0*f.width/view.width,243.0*f.height/view.height)
        assertEquals(amended.lat,view.points.first().lat,1e-8)
        assertEquals(amended.lon,view.points.first().lon,1e-8)
        renderFixture(layout,"yedidim-map-draw-mode.png")
        view.beginNavigation(); view.zoom(1)
        val beforeDrag=view.screenPosition(view.points.first())!!
        val now=android.os.SystemClock.uptimeMillis()
        for((action,x,y) in listOf(Triple(MotionEvent.ACTION_DOWN,250f,275f),Triple(MotionEvent.ACTION_MOVE,290f,306f))) {
            MotionEvent.obtain(now,now+12,action,x,y,0).also { view.dispatchTouchEvent(it); it.recycle() }
        }
        assertEquals(beforeDrag.x+40,view.screenPosition(view.points.first())!!.x,0.001)
        assertEquals(beforeDrag.y+31,view.screenPosition(view.points.first())!!.y,0.001)
        assertEquals(1,reads.get())
        banner.text="תצוגה מקדימה, לפני טעינה"
        renderFixture(layout,"yedidim-map-preview.png")
        MotionEvent.obtain(now,now+24,MotionEvent.ACTION_UP,290f,306f,0).also { view.dispatchTouchEvent(it); it.recycle() }
        assertEquals(beforeDrag.x+40,view.screenPosition(view.points.first())!!.x,0.1)
        assertEquals(1,reads.get())
        view.applyNavigation()
        waitFor { status.get()==MapStatus.PROVIDER_QUOTA }
        assertEquals(2,reads.get()); assertTrue(view.isLoaded())
        click(view,210f,474f)
        val expected=f.at(210.0*f.width/view.width,474.0*f.height/view.height)
        assertEquals(expected.lat,view.points.last().lat,1e-8); assertEquals(expected.lon,view.points.last().lon,1e-8)
        assertTrue(Geometry.valid(view.points))
        renderFixture(layout,"yedidim-map-provider-quota.png")
        view.beginNavigation(); view.zoom(-1); view.applyNavigation()
        waitFor { status.get()==MapStatus.LOCAL_QUOTA }
        assertEquals(3,reads.get()); assertTrue(view.isLoaded()); assertTrue(Geometry.valid(view.points))
        renderFixture(layout,"yedidim-map-local-quota.png")
        assertEquals(4,view.points.size)
    }
    @Test fun hardLocalCapBlocksConnectionAndHttp429IsProviderQuota() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val cfg=Config(a); val reads=AtomicInteger()
        val layer=StaticGoogleLayer(a,cfg,{"fixture-key-not-real"},{true}) {
            reads.incrementAndGet()
            object: java.net.HttpURLConnection(java.net.URL("https://example.invalid/")) {
                override fun getResponseCode(): Int=429
                override fun usingProxy(): Boolean=false
                override fun connect() {}
                override fun disconnect() {}
            }
        }
        repeat(30) { assertEquals(MapStatus.PROVIDER_QUOTA,layer.load(MapFrame.frame(MapFrame.regionCenter,15,365,340)).status) }
        repeat(2) { assertEquals(MapStatus.LOCAL_QUOTA,layer.load(MapFrame.frame(MapFrame.regionCenter,15,365,340)).status) }
        assertEquals(30,reads.get())
    }
    @Test fun editorDraftAndSavedAreasAreIndependentAndRestoreCorrectCamera() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val cfg=Config(a)
        val saved=Zone("אזור לדוגמה",listOf(Point(31.1,35.1),Point(31.11,35.1),Point(31.11,35.11)))
        cfg.zones=listOf(saved); cfg.trial=false; cfg.minutes=19
        val draft=ZoneDraft("טיוטה",listOf(Point(31.2,35.2),Point(31.22,35.22)),MapCamera(MapFrame.regionCenter,16))
        cfg.putZoneDraft(saved,draft)
        val after=Config(a)
        assertEquals(listOf(saved),after.zones); assertFalse(after.trial); assertEquals(19,after.minutes)
        assertEquals(draft,after.zoneDraft(saved)); assertNull(after.zoneDraft(null))
        after.putZoneDraft(saved,null)
        assertNull(Config(a).zoneDraft(saved)); assertEquals(listOf(saved),Config(a).zones)
    }
    private fun drag(view: View,x: Float,y: Float,xx: Float,yy: Float) {
        val now=android.os.SystemClock.uptimeMillis()
        listOf(Triple(MotionEvent.ACTION_DOWN,x,y),Triple(MotionEvent.ACTION_MOVE,xx,yy),Triple(MotionEvent.ACTION_UP,xx,yy)).forEachIndexed { i,e ->
            MotionEvent.obtain(now,now+i*12L,e.first,e.second,e.third,0).also { view.dispatchTouchEvent(it); it.recycle() }
        }
    }
    private fun size(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(620,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(620,View.MeasureSpec.EXACTLY))
        view.layout(0,0,620,620)
    }
    private fun click(view: View,x: Float,y: Float) {
        val now=android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,x,y,0).also { view.dispatchTouchEvent(it); it.recycle() }
        MotionEvent.obtain(now,now+10,MotionEvent.ACTION_UP,x,y,0).also { view.dispatchTouchEvent(it); it.recycle() }
    }
    private fun waitFor(predicate: ()->Boolean) {
        val looper=Shadows.shadowOf(Looper.getMainLooper())
        repeat(75) {
            looper.idleFor(Duration.ofMillis(25))
            if(predicate()) return
            Thread.sleep(16)
        }
        assertTrue("expected map state",predicate())
    }
    private fun fixture(f: MapFrame): Bitmap {
        val bmp=Bitmap.createBitmap(f.width*2,f.height*2,Bitmap.Config.ARGB_8888)
        val c=Canvas(bmp); val p=Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.rgb(238,234,218))
        p.color=Color.rgb(216,231,198); c.drawRoundRect(60f,bmp.height*0.15f,bmp.width*0.47f,bmp.height*0.55f,42f,42f,p)
        val roads=listOf(floatArrayOf(0f,260f,bmp.width.toFloat(),214f),floatArrayOf(80f,0f,543f,bmp.height.toFloat()),
            floatArrayOf(0f,449f,bmp.width.toFloat(),380f),floatArrayOf(289f,0f,222f,bmp.height.toFloat()))
        roads.forEachIndexed { i,r ->
            p.strokeWidth=if(i==0) 22f else 15f;p.color=Color.rgb(198,187,161); c.drawLine(r[0],r[1],r[2],r[3],p)
            p.strokeWidth-=4f;p.color=Color.rgb(255,255,248); c.drawLine(r[0],r[1],r[2],r[3],p)
        }
        p.color=Color.rgb(62,75,67);p.textSize=28f
        c.drawText("שדרת הדוגמה",40f,213f,p); c.drawText("גן לדוגמה",82f,330f,p)
        c.drawText("רחוב הסימון",bmp.width*.55f,369f,p)
        p.color=Color.WHITE; c.drawRect(0f,bmp.height-56f,bmp.width.toFloat(),bmp.height.toFloat(),p)
        p.color=Color.DKGRAY;p.textSize=22f;c.drawText("איור בדיקה בלבד · לא מפה חיה",32f,bmp.height-24f,p)
        return bmp
    }
    private fun renderFixture(view: View,filename: String="yedidim-map-test-fixture.png") {
        val dir=System.getProperty("yd.screens") ?: return
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val file=File(dir,filename)
        file.parentFile?.mkdirs(); file.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bmp.recycle()
    }
}
