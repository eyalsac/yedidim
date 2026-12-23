package il.yedidimfilter.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import kotlin.math.*

internal data class MapCamera(val center: Point,val zoom: Int)
internal data class ZoneDraft(val name: String,val points: List<Point>,val camera: MapCamera?)
internal data class PairXY(val x: Double,val y: Double)
internal data class MapFrame(val center: Point,val zoom: Int,val width: Int,val height: Int) {
    init { require(center.valid && abs(center.lat)<=85 && zoom in 6..20 && width in 1..640 && height in 1..640) }
    private val size: Double get() = (256L shl zoom).toDouble()
    private val focus = world(center)
    fun at(x: Double,y: Double): Point=point(PairXY(focus.x+(x-width/2.0)/size,focus.y+(y-height/2.0)/size))
    fun pixel(p: Point): PairXY {
        val w=world(p)
        return PairXY(width/2.0+(w.x-focus.x)*size,height/2.0+(w.y-focus.y)*size)
    }
    fun zoomAt(steps: Int,x: Double,y: Double): MapFrame {
        val next=(zoom+steps).coerceIn(6,20)
        val pin=world(at(x,y)); val z=(256L shl next).toDouble()
        return frame(point(PairXY(pin.x-(x-width/2.0)/z,pin.y-(y-height/2.0)/z)),next,width,height)
    }
    fun panBy(dx: Double,dy: Double): MapFrame=frame(at(width/2.0-dx,height/2.0-dy),zoom,width,height)
    companion object {
        val regionCenter=Point((29.3+33.5)/2,(33.95+36.1)/2)
        private fun norm(value: Double)=round(value*1_000_000.0)/1_000_000.0
        fun frame(p: Point,z: Int,w: Int,h: Int)=MapFrame(Point(norm(p.lat.coerceIn(29.3,33.5)),norm(p.lon.coerceIn(33.95,36.1))),z.coerceIn(6,20),w,h)
        fun world(p: Point): PairXY {
            val latitude=Math.toRadians(p.lat.coerceIn(-85.0,85.0))
            return PairXY((p.lon+180.0)/360.0,(1.0-asinh(tan(latitude))/PI)/2.0)
        }
        fun point(w: PairXY): Point=Point(Math.toDegrees(atan(sinh(PI*(1.0-2.0*w.y)))),w.x*360.0-180.0)
        fun fit(points: List<Point>,w: Int,h: Int): MapFrame {
            if(points.isEmpty()) return frame(regionCenter,8,w,h)
            val wp=points.map(::world)
            val lx=wp.minOf { it.x }; val rx=wp.maxOf { it.x }; val ty=wp.minOf { it.y }; val by=wp.maxOf { it.y }
            val pos=point(PairXY((lx+rx)/2.0,(ty+by)/2.0))
            val xf=(w*0.65)/(256.0*max(rx-lx,1e-7)); val yf=(h*0.60)/(256.0*max(by-ty,1e-7))
            return frame(pos,floor(log2(min(xf,yf))).toInt().coerceIn(6,17),w,h)
        }
    }
}
internal enum class MapStatus(val text: String) {
    NEED_KEY("כדי לראות רחובות ומקומות, הגדר מפתח לרקע הרחובות."), LOADING("טוען מפת רחובות…"),
    READY("מפת רחובות פעילה. הקש על המפה כדי להוסיף פינה."),
    OFFLINE("אין אינטרנט. המפה לא עודכנה."),
    LOCAL_QUOTA("מכסת המסנן להיום מוצתה (30 טעינות). אם המפה עדיין מוצגת, אפשר להמשיך לצייר ולשמור עליה."),
    PROVIDER_QUOTA("גוגל הגבילה טעינות מפה. אם המפה עדיין מוצגת, אפשר להמשיך לצייר ולשמור עליה."),
    ACCESS("מפתח המפה נדחה. בדוק שהפעלת את Maps Static API, שהמפתח מוגבל לו, ושהבקשות ללא חתימה מותרות במכסה שקבעת."),
    INVALID("לא התקבלה מפת רחובות תקינה. נסה לטעון מחדש.");
}
internal data class MapImage(val status: MapStatus,val bitmap: Bitmap?=null)
internal fun interface StreetLayer { fun load(frame: MapFrame): MapImage }
internal class StaticGoogleLayer(private val ctx: Context,private val cfg: Config,
    private val keyProvider: ()->String?=cfg::viewKey,
    private val hasNetwork: ()->Boolean={ AndroidState.online(ctx) },
    private val open: (Uri)->HttpURLConnection={ URL(it.toString()).openConnection() as HttpURLConnection }
) : StreetLayer {
    override fun load(frame: MapFrame): MapImage {
        val key=keyProvider() ?: return MapImage(MapStatus.NEED_KEY)
        if(!hasNetwork()) return MapImage(MapStatus.OFFLINE)
        try { cfg.debit("static_map",30) } catch(e: GeoFailure) { return MapImage(if(e.why==Why.QUOTA) MapStatus.LOCAL_QUOTA else MapStatus.INVALID) }
        val uri=requestUri(frame,key)
        val c=runCatching { open(uri) }.getOrElse { return MapImage(MapStatus.INVALID) }
        val limit=Deadline({SystemClock.elapsedRealtime()},12_000)
        try {
            c.connectTimeout=4600; c.readTimeout=4600; c.instanceFollowRedirects=false; c.useCaches=false
            c.setRequestProperty("X-Android-Package",ctx.packageName)
            val fingerprint=AndroidState.cert(ctx)
            if(fingerprint.isNotBlank()) c.setRequestProperty("X-Android-Cert",fingerprint)
            val code=c.responseCode
            if(code==429) return MapImage(MapStatus.PROVIDER_QUOTA)
            if(code==401 || code==403) return MapImage(MapStatus.ACCESS)
            if(code!=200 || c.getHeaderField("X-Staticmap-API-Warning")!=null ||
                c.contentType?.startsWith("image/")!=true) return MapImage(MapStatus.INVALID)
            val bytes=c.inputStream.use { input ->
                val chunk=ByteArray(8192); val out=ByteArrayOutputStream()
                while(true) { limit.remaining(); val n=input.read(chunk); if(n<0) break; if(out.size()+n>4_000_000) return MapImage(MapStatus.INVALID); out.write(chunk,0,n) }
                out.toByteArray()
            }
            val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            if(options.outWidth!=frame.width*2 || options.outHeight!=frame.height*2) return MapImage(MapStatus.INVALID)
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return MapImage(MapStatus.INVALID)
            return MapImage(MapStatus.READY,bitmap)
        } catch (_: SocketTimeoutException) { return MapImage(MapStatus.INVALID) }
          catch (_: Exception) { return MapImage(if(hasNetwork()) MapStatus.INVALID else MapStatus.OFFLINE) }
        finally { c.disconnect() }
    }
    companion object {
        fun requestUri(frame: MapFrame,key: String): Uri = Uri.Builder().scheme("https").authority("maps.googleapis.com").path("maps/api/staticmap")
            .appendQueryParameter("center",String.format(Locale.US,"%.6f,%.6f",frame.center.lat,frame.center.lon))
            .appendQueryParameter("zoom",frame.zoom.toString()).appendQueryParameter("size","${frame.width}x${frame.height}")
            .appendQueryParameter("scale","2").appendQueryParameter("maptype","roadmap").appendQueryParameter("language","he")
            .appendQueryParameter("region","IL").appendQueryParameter("format","png").appendQueryParameter("key",key).build()
    }
}
