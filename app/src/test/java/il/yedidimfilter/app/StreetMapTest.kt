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
        view.zoom(1); view.zoom(1); click(view,285f,440f)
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
        view.zoom(1); click(view,100f,120f); assertTrue(view.points.isEmpty())
        waitFor { state.get()==MapStatus.OFFLINE }
        click(view,110f,123f)
        val f=first.get()
        val expected=f.at(110.0*f.width/view.width,123.0*f.height/view.height)
        assertEquals(expected.lat,view.points.single().lat,1e-8)
        assertEquals(expected.lon,view.points.single().lon,1e-8)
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
    private fun renderFixture(view: View) {
        val dir=System.getProperty("yd.screens") ?: return
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val file=File(dir,"yedidim-map-test-fixture.png")
        file.parentFile?.mkdirs(); file.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bmp.recycle()
    }
}
