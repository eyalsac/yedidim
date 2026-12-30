package il.yedidimfilter.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class Config(private val context: Context) {
    val p = context.getSharedPreferences("choices", Context.MODE_PRIVATE)
    var enabled: Boolean get() = p.getBoolean("enabled", false); set(v) { p.edit().putBoolean("enabled",v).apply() }
    var trial: Boolean get() = p.getBoolean("trial", true); set(v) { p.edit().putBoolean("trial",v).apply() }
    var pkg: String get() = p.getString("pkg", "") ?: ""; set(v) { p.edit().putString("pkg",v).apply() }
    var minutes: Int get() = p.getInt("minutes",10).coerceIn(1,120); set(v) { p.edit().putInt("minutes",v.coerceIn(1,120)).apply() }
    var quietEnabled: Boolean get() = p.getBoolean("quiet_on", false); set(v) { p.edit().putBoolean("quiet_on",v).apply() }
    var quietStart: Int get() = p.getInt("quiet_start",23*60); set(v) { p.edit().putInt("quiet_start",v.coerceIn(0,1439)).apply() }
    var quietEnd: Int get() = p.getInt("quiet_end",6*60+30); set(v) { p.edit().putInt("quiet_end",v.coerceIn(0,1439)).apply() }
    /** True inside the configured quiet window; only urgent words pass then. */
    fun quietNow(minute: Int = java.time.LocalTime.now().let { it.hour*60+it.minute }): Boolean =
        quietAt(quietEnabled,quietStart,quietEnd,minute)
    var words: List<String>
        get() = p.getString("words", null)?.split('\n')?.filter { it.isNotBlank() } ?: Filter.defaultWords
        set(v) { p.edit().putString("words", v.take(100).joinToString("\n")).apply() }
    /** Roads he listed: an alert that names only one of them, with no house number, is always filtered. */
    var mainRoads: List<String>
        get() = p.getString("main_roads", null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) { p.edit().putString("main_roads", v.take(60).joinToString("\n")).apply() }
    /** An alert that contains one of these strings is always forwarded, before any Google call. */
    var whiteList: List<String>
        get() = p.getString("white_list", null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) { p.edit().putString("white_list", v.take(60).joinToString("\n")).apply() }
    /** An alert that contains one of these strings is always filtered, before any Google call. */
    var blackList: List<String>
        get() = p.getString("black_list", null)?.split('\n')?.filter { it.isNotBlank() }
            ?: mainRoads          // the road list he typed earlier becomes the first black list
        set(v) { p.edit().putString("black_list", v.take(60).joinToString("\n")).apply() }
    var sound: Uri? get() = p.getString("sound", null)?.let(Uri::parse)
        set(v) { p.edit().putString("sound",v?.toString()).putLong("sound_rev",System.currentTimeMillis()).apply() }
    /** Every stored rule, so a change mid-decision can be detected. Each key must be read with the type it was written with. */
    fun rulesStamp(): List<Any?> = runCatching {
        listOf(p.getString("venue_aliases",null),p.getInt("minutes",10),p.getString("words",null),p.getString("zones",null),
            p.getString("key_enc",null),p.getString("main_roads",null),p.getBoolean("quiet_on",false),p.getInt("quiet_start",-1),p.getInt("quiet_end",-1),
            p.getString("white_list",null),p.getString("black_list",null))
    }.getOrElse { emptyList() }
    val eventChannel get() = "events-" + p.getLong("sound_rev",0)
    var venueAliases: List<VenueAlias>
        get()=runCatching {
            val items=JSONArray(p.getString("venue_aliases","[]"))
            (0 until items.length().coerceAtMost(VenueAlias.LIMIT)).mapNotNull { i ->
                val row=items.optJSONObject(i) ?: return@mapNotNull null
                VenueAlias.create(row.optString("name"),row.optString("city"),row.optString("street"))
            }
        }.getOrDefault(emptyList())
        set(value) {
            val items=JSONArray()
            value.take(VenueAlias.LIMIT).forEach { items.put(JSONObject().put("name",it.name).put("city",it.address.city).put("street",it.streetLine)) }
            p.edit().putString("venue_aliases",items.toString()).apply()
        }
    var zones: List<Zone>
        get() = runCatching {
            val a = JSONArray(p.getString("zones","[]")); (0 until a.length()).mapNotNull {
                val o=a.getJSONObject(it); val arr=o.getJSONArray("vertices")
                val pts=(0 until arr.length()).map { i -> arr.getJSONArray(i).let { p -> Point(p.getDouble(0),p.getDouble(1)) } }
                if (Geometry.valid(pts)) Zone(o.getString("name"),pts) else null
            }
        }.getOrDefault(emptyList())
        set(v) { p.edit().putString("zones",JSONArray().apply { v.forEach { zone -> put(JSONObject().put("name",zone.name)
            .put("vertices", JSONArray().apply { zone.vertices.forEach { put(JSONArray().put(it.lat).put(it.lon)) } })) } }.toString()).apply() }
    private fun draftKey(zone: Zone?): String {
        if(zone==null) return "zone_draft_new"
        val content=JSONArray().put(zone.name).put(JSONArray().apply {
            zone.vertices.forEach { put(JSONArray().put(it.lat).put(it.lon)) }
        }).toString()
        val id=MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
        return "zone_draft_"+Base64.encodeToString(id,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    fun zoneDraft(zone: Zone?): ZoneDraft? = runCatching {
        val data=JSONObject(p.getString(draftKey(zone),null) ?: return null)
        val array=data.getJSONArray("points")
        val pts=(0 until array.length().coerceAtMost(100)).map { i -> array.getJSONArray(i).let { a -> Point(a.getDouble(0),a.getDouble(1)) } }.filter { it.valid }
        val c=data.optJSONArray("camera")?.let { a -> MapCamera(Point(a.getDouble(0),a.getDouble(1)),a.getInt(2)) }
            ?.takeIf { it.center.valid && it.zoom in 6..20 }
        ZoneDraft(data.optString("name").take(50),pts,c)
    }.getOrNull()
    fun putZoneDraft(zone: Zone?,draft: ZoneDraft?) {
        val edit=p.edit(); val k=draftKey(zone)
        if(draft==null) edit.remove(k) else edit.putString(k,JSONObject().put("name",draft.name.take(50))
            .put("points",JSONArray().apply { draft.points.take(100).forEach { put(JSONArray().put(it.lat).put(it.lon)) } })
            .put("camera",draft.camera?.let { JSONArray().put(it.center.lat).put(it.center.lon).put(it.zoom) }).toString())
        edit.apply()
    }
    fun key(): String? = loadKey("key")
    fun viewKey(): String? = loadKey("street_key")
    fun saveKey(value: String) = saveSecret("key",value)
    fun saveViewKey(value: String) = saveSecret("street_key",value)
    private fun loadKey(slot: String): String? = runCatching {
        val iv=p.getString("${slot}_iv",null) ?: return null
        val encrypted=p.getString("${slot}_enc",null) ?: return null
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP))) }
            .doFinal(Base64.decode(encrypted,Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }.getOrNull()
    private fun saveSecret(slot: String,value: String) {
        if (value.isEmpty()) { check(p.edit().remove("${slot}_iv").remove("${slot}_enc").commit()); return }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,secret()) }
        val data=cipher.doFinal(value.toByteArray())
        check(p.edit().putString("${slot}_iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP)).putString("${slot}_enc",Base64.encodeToString(data,Base64.NO_WRAP)).commit())
    }
    private fun secret(): SecretKey = synchronized(vaultLock) {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }; val name="maps-aes-v1"
        (store.getKey(name,null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun debit(kind: String, cap: Int = 100) = synchronized(quotaLock) {
        val day=LocalDate.now(ZoneId.of("America/Los_Angeles")).toEpochDay()
        val stored=p.getLong("day_$kind",0L)
        val used=if (stored >= day) p.getInt("usage_$kind",0) else 0
        if (used>=cap) throw GeoFailure(Why.QUOTA)
        if (!p.edit().putLong("day_$kind",maxOf(day,stored)).putInt("usage_$kind",used+1).commit()) throw GeoFailure(Why.SERVICE)
    }
    companion object { private val vaultLock=Any(); private val quotaLock=Any() }
}

/** Keeps the last few unexpected failures on the device so a crash can be reported without a cable. */
internal object Guard {
    private fun file(ctx: Context)=java.io.File(ctx.filesDir,"crash.txt")
    fun record(ctx: Context,t: Throwable) {
        runCatching {
            val stamp=java.text.SimpleDateFormat("dd/MM HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date())
            val entry=stamp+"\n"+android.util.Log.getStackTraceString(t).take(4000)+"\n---\n"
            val old=runCatching { file(ctx).takeIf { it.exists() }?.readText().orEmpty() }.getOrDefault("")
            file(ctx).writeText((entry+old).take(12_000))
        }
    }
    fun last(ctx: Context): String = runCatching { file(ctx).takeIf { it.exists() }?.readText().orEmpty() }.getOrDefault("")
    fun clear(ctx: Context) { runCatching { file(ctx).delete() } }
}

/** A tiny local record of what the notification listener actually saw, so silence can be explained. */
internal object Watch {
    private fun p(ctx: Context)=ctx.getSharedPreferences("watch",Context.MODE_PRIVATE)
    fun connected(ctx: Context) { p(ctx).edit().putLong("connected_at",System.currentTimeMillis()).apply() }
    /** Called for every notification the listener is handed, before any filtering. */
    fun note(ctx: Context,pkg: String,source: String) {
        val now=System.currentTimeMillis(); val prefs=p(ctx)
        val edits=prefs.edit()
        if(pkg!=prefs.getString("pkg","") || now-prefs.getLong("at",0)>20_000) edits.putString("pkg",pkg).putLong("at",now)
        edits.putInt("total",prefs.getInt("total",0)+1)
        if(pkg.isNotBlank() && pkg==source) edits.putInt("matched",prefs.getInt("matched",0)+1).putLong("matched_at",now)
        val known=prefs.getString("packages","").orEmpty().lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val f=line.split('|'); if(f.size<3) null else Triple(f[0],f[1].toIntOrNull() ?: 0,f[2].toLongOrNull() ?: 0)
        }.toMutableList()
        val i=known.indexOfFirst { it.first==pkg }
        if(i>=0) known[i]=Triple(pkg,known[i].second+1,now) else known.add(Triple(pkg,1,now))
        edits.putString("packages",known.sortedByDescending { it.third }.take(5).joinToString("\n") { "${it.first}|${it.second}|${it.third}" })
        edits.apply()
    }
    data class Seen(val pkg: String,val count: Int,val at: Long)
    fun total(ctx: Context)=p(ctx).getInt("total",0)
    fun matched(ctx: Context)=p(ctx).getInt("matched",0)
    fun connectedAt(ctx: Context)=p(ctx).getLong("connected_at",0)
    fun recent(ctx: Context): List<Seen> = p(ctx).getString("packages","").orEmpty().lines().filter { it.isNotBlank() }.mapNotNull { line ->
        val f=line.split('|'); if(f.size<3) null else Seen(f[0],f[1].toIntOrNull() ?: 0,f[2].toLongOrNull() ?: 0)
    }
    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}

internal object AndroidState {
    val io=Executors.newFixedThreadPool(4)
    fun listener(ctx: Context)=ComponentName(ctx,YedidimListener::class.java)
    fun permitted(ctx: Context, p: String)=ctx.checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED
    fun listening(ctx: Context)=ctx.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(listener(ctx))
    fun notifications(ctx: Context)=ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    fun location(ctx: Context)=permitted(ctx,Manifest.permission.ACCESS_FINE_LOCATION) && ctx.getSystemService(LocationManager::class.java).isLocationEnabled
    fun background(ctx: Context)=permitted(ctx,Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    fun battery(ctx: Context)=ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    fun online(ctx: Context): Boolean {
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true
    }
    fun origin(ctx: Context, limit: Deadline): Fix? {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED || !location(ctx)) return null
        val lm=ctx.getSystemService(LocationManager::class.java)
        val sources=listOf(LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        fun Location.toFix()=Fix(Point(latitude,longitude),if (hasAccuracy() && !isMockProvider()) accuracy.toDouble() else Double.NaN,
            (SystemClock.elapsedRealtimeNanos()-elapsedRealtimeNanos)/1e9)
        sources.mapNotNull { runCatching { lm.getLastKnownLocation(it)?.toFix() }.getOrNull() }.filter { it.usable }
            .minByOrNull { it.accuracyM + it.ageSec*10 }?.let { return it }
        if (sources.isEmpty()) return null
        val signal=CancellationSignal()
        val fix=AtomicReference<Fix?>(null)
        val arrived=CountDownLatch(1)
        val count=java.util.concurrent.atomic.AtomicInteger(sources.size)
        val handler=Handler(Looper.getMainLooper())
        @Suppress("DEPRECATION")
        fun start(provider: String) {
            if(ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) throw GeoFailure(Why.LOCATION)
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider,signal,{ it.run() }) { loc ->
                    val converted=loc?.toFix()?.takeIf { it.usable }
                    if (converted!=null) fix.compareAndSet(null,converted)
                    if (converted!=null || count.decrementAndGet()==0) arrived.countDown()
                }
            } else {
                val listener=object: android.location.LocationListener {
                    override fun onLocationChanged(l: Location) {
                        val converted=l.toFix().takeIf { it.usable }
                        if (converted!=null) fix.compareAndSet(null,converted)
                        if (converted!=null || count.decrementAndGet()==0) arrived.countDown()
                    }
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                }
                oldListeners.add(listener)
                lm.requestSingleUpdate(provider,listener,handler.looper)
            }
        }
        try {
            sources.forEach { runCatching { start(it) }.onFailure { if(count.decrementAndGet()==0) arrived.countDown() } }
            arrived.await(minOf(limit.remaining(),4_800),TimeUnit.MILLISECONDS)
            limit.remaining()
            return fix.get()
        } finally { signal.cancel(); oldListeners.removeAllFor(lm) }
    }
    @Suppress("DEPRECATION") private fun Location.isMockProvider()=if(Build.VERSION.SDK_INT>=31) isMock else isFromMockProvider
    private val oldListeners = object {
        private val all=ThreadLocal.withInitial { mutableListOf<android.location.LocationListener>() }
        fun add(l: android.location.LocationListener) { all.get()!!.add(l) }
        fun removeAllFor(lm: LocationManager) { all.get()?.forEach { runCatching { lm.removeUpdates(it) } }; all.remove() }
    }
    fun cert(ctx: Context): String {
        @Suppress("DEPRECATION") val info=ctx.packageManager.getPackageInfo(ctx.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
        val cert=info.signingInfo?.apkContentsSigners?.singleOrNull() ?: return ""
        return MessageDigest.getInstance("SHA-1").digest(cert.toByteArray()).joinToString("") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
    }
}

internal enum class GeocodeStatus(val label: String) {
    ZERO("גוגל לא החזירה תוצאות לכתובת."),
    EMPTY("גוגל החזירה רשימת תוצאות ריקה."),
    PARTIAL("גוגל החזירה התאמה חלקית בלבד או לא אימתה את כל פרטי הכתובת."),
    NOT_ROOFTOP("גוגל החזירה מיקום שאינו מדויק עד רמת כתובת."),
    COMPONENT("בתשובת גוגל חסר פרט מאמת או שהוא אינו תואם: רחוב, מספר, יישוב או מדינה."),
    COORDINATES("גוגל לא סיפקה נקודת מיקום תקינה להתאמה."),
    MULTIPLE("גוגל החזירה יותר ממיקום מדויק אחד לאותה כתובת."),
    CROSSING_UNCONFIRMED("גוגל לא אימתה צומת מדויק של שני הרחובות ביישוב שצוין."),
    INTERPOLATED("גוגל מיקמה את הכתובת בהערכה לאורך הרחוב, עם התאמה מלאה לרחוב, למספר וליישוב."),
    EXACT("הכתובת אומתה ברמת כתובת מדויקת."),
    CROSSING_EXACT("גוגל אימתה צומת של שני הרחובות ביישוב שצוין.")
}
internal enum class GeocodeField(val label: String) {
    STREET("רחוב"), NUMBER("מספר בית"), CITY("יישוב"), COUNTRY("מדינה")
}
internal data class GeocodeIssue(val field: GeocodeField,val missing: Boolean) {
    val label get() = "${field.label}: ${if(missing) "חסר" else "לא תואם"}"
}
internal data class GeocodeDiagnostic(val status: GeocodeStatus,val issues: List<GeocodeIssue> = emptyList()) {
    val label get() = if(issues.isEmpty()) status.label else
        "גוגל החזירה מיקום ברמת כתובת, אך פרטי האימות לא התאימו: ${issues.joinToString("; ") { it.label }}."
    /** Short, value-free category so a private journal export can show why an address was not used. */
    val code: String get() = when(status) {
        GeocodeStatus.ZERO -> "לא נמצאה כתובת"
        GeocodeStatus.EMPTY -> "תשובה ריקה"
        GeocodeStatus.PARTIAL -> "התאמה חלקית"
        GeocodeStatus.NOT_ROOFTOP -> "מיקום לא מדויק"
        GeocodeStatus.COMPONENT -> if(issues.isEmpty()) "פרט כתובת לא תואם"
            else "פרט לא תואם: ${issues.joinToString(", ") { it.field.label }}"
        GeocodeStatus.COORDINATES -> "מיקום לא תקין"
        GeocodeStatus.MULTIPLE -> "כמה מיקומים"
        GeocodeStatus.CROSSING_UNCONFIRMED -> "צומת לא מאומת"
        GeocodeStatus.INTERPOLATED -> "מיקום מקורב לאורך הרחוב"
        GeocodeStatus.EXACT -> "מדויק"
        GeocodeStatus.CROSSING_EXACT -> "צומת מדויק"
    }
}
internal data class GeocodeCheck(val status: GeocodeStatus,val point: Point?=null,val issues: List<GeocodeIssue> = emptyList(),
                                 val area: StreetArea?=null) {
    val diagnostic get() = GeocodeDiagnostic(status,issues)
}
private val geocodeEvidence=compareBy<GeocodeCheck>({ it.status.ordinal },{ -it.issues.size })
internal class GoogleMaps(private val ctx: Context,private val config: Config,
    private val testReport: ((GeocodeDiagnostic)->Unit)?=null) : MapProvider {
    private val signingCert by lazy { AndroidState.cert(ctx) }
    var last: GeocodeDiagnostic?=null
        private set
    private fun report(check: GeocodeCheck) { val d=check.diagnostic; last=d; testReport?.invoke(d) }
    private fun query(url: String, body: JSONObject?, kind: String, limit: Deadline): JSONObject {
        if (!AndroidState.online(ctx)) throw GeoFailure(Why.NETWORK)
        val key=config.key()?.takeIf { it.isNotBlank() } ?: throw GeoFailure(Why.KEY)
        limit.remaining()
        config.debit(kind)
        val c=URL(url).openConnection() as HttpURLConnection
        try {
            val timeout=limit.remaining().coerceIn(1,4800).toInt()
            c.connectTimeout=timeout; c.readTimeout=timeout; c.instanceFollowRedirects=false; c.useCaches=false
            c.setRequestProperty("X-Android-Package",ctx.packageName)
            c.setRequestProperty("X-Android-Cert",signingCert)
            c.setRequestProperty("X-Goog-Api-Key",key)
            if (body!=null) {
                c.requestMethod="POST"; c.doOutput=true
                c.setRequestProperty("Content-Type","application/json; charset=utf-8")
                c.setRequestProperty("X-Goog-FieldMask","routes.duration,fallbackInfo")
                val bytes=body.toString().toByteArray(Charsets.UTF_8); c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status=c.responseCode
            requireOkHttp(status)
            val bytes=c.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream(); val chunk=ByteArray(4096)
                while(true) { limit.remaining(); val n=input.read(chunk); if(n<0) break; if(out.size()+n>256_000) throw GeoFailure(Why.SERVICE); out.write(chunk,0,n) }
                out.toByteArray()
            }
            limit.remaining(); return JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (e: GeoFailure) { throw e }
        catch (_: SocketTimeoutException) { limit.remaining(); throw GeoFailure(Why.SERVICE) }
        catch (_: Exception) { throw GeoFailure(if(AndroidState.online(ctx)) Why.SERVICE else Why.NETWORK) }
        finally { c.disconnect() }
    }
    override fun locate(candidates: List<Candidate>,limit: Deadline): Pair<Candidate,Point>? {
        val key=config.key()?.takeIf { it.isNotBlank() } ?: throw GeoFailure(Why.KEY)
        var best=GeocodeCheck(GeocodeStatus.ZERO)
        for (candidate in candidates) {
            val check=response(query(geocodeUrl(candidate,key),null,"geocode",limit),candidate)
            if(check.status==GeocodeStatus.MULTIPLE) { report(check); return null }
            if(check.point!=null) { report(check); return candidate to check.point }
            if(geocodeEvidence.compare(check,best)>0) best=check
        }
        report(best)
        return null
    }
    override fun streetArea(candidates: List<Candidate>,limit: Deadline): Pair<Candidate,StreetArea>? {
        val key=config.key()?.takeIf { it.isNotBlank() } ?: throw GeoFailure(Why.KEY)
        var best=GeocodeCheck(GeocodeStatus.ZERO)
        for(candidate in candidates) {
            val check=streetCheck(query(geocodeUrl(candidate,key),null,"geocode",limit),candidate)
            if(check.status==GeocodeStatus.MULTIPLE) { report(check); return null }
            check.area?.let { report(check); return candidate to it }
            if(geocodeEvidence.compare(check,best)>0) best=check
        }
        report(best)
        return null
    }
    override fun drivingSeconds(from: Point,to: Point,limit: Deadline): Double? {
        fun coord(p: Point)=JSONObject().put("location",JSONObject().put("latLng",JSONObject().put("latitude",p.lat).put("longitude",p.lon)))
        val body=JSONObject().put("origin",coord(from)).put("destination",coord(to)).put("travelMode","DRIVE")
            .put("routingPreference","TRAFFIC_AWARE")
        val result=query("https://routes.googleapis.com/directions/v2:computeRoutes",body,"routes",limit)
        return trafficDuration(result)
    }
    companion object {
        fun geocodeUrl(c: Candidate,key: String): String {
            fun enc(s: String)=URLEncoder.encode(s,"UTF-8")
            // Country is specified only by the components filter. Duplicating it in address can yield ZERO_RESULTS.
            return "https://maps.googleapis.com/maps/api/geocode/json?language=he&components=country%3AIL&address=${enc(c.query)}&key=${enc(key)}"
        }
        fun requireOkHttp(status: Int) {
            if(status !in 200..299) throw GeoFailure(when(status) { 401,403->Why.KEY; 429->Why.QUOTA; else->Why.SERVICE })
        }
        fun response(obj: JSONObject,c: Candidate): GeocodeCheck {
            when(obj.optString("status")) {
                "ZERO_RESULTS" -> return GeocodeCheck(GeocodeStatus.ZERO)
                "OVER_DAILY_LIMIT","OVER_QUERY_LIMIT" -> throw GeoFailure(Why.QUOTA)
                "REQUEST_DENIED" -> throw GeoFailure(Why.KEY)
                "OK" -> Unit
                else -> throw GeoFailure(Why.SERVICE)
            }
            val results=obj.optJSONArray("results") ?: throw GeoFailure(Why.SERVICE)
            val items=(0 until results.length()).map { results.getJSONObject(it) }
            val checked=items.map { inspect(it,c) }
            if(c.crossStreet!=null) {
                val exact=items.zip(checked).mapNotNull { (item,check) ->
                    check.point?.let { it to item.optString("place_id") }
                }.distinct()
                if(exact.size>1) return GeocodeCheck(GeocodeStatus.MULTIPLE)
                return exact.singleOrNull()?.let { GeocodeCheck(GeocodeStatus.CROSSING_EXACT,it.first) }
                    ?: checked.maxWithOrNull(geocodeEvidence) ?: GeocodeCheck(GeocodeStatus.EMPTY)
            }
            // A building-precision result wins; a single interpolated street position is used when there is no better one.
            val roof=checked.filter { it.status==GeocodeStatus.EXACT }.mapNotNull { it.point }.distinct()
            val interpolated=checked.filter { it.status==GeocodeStatus.INTERPOLATED }.mapNotNull { it.point }.distinct()
            return when {
                roof.size==1 -> GeocodeCheck(GeocodeStatus.EXACT,roof[0])
                roof.size>1 -> GeocodeCheck(GeocodeStatus.MULTIPLE)
                interpolated.size==1 -> GeocodeCheck(GeocodeStatus.INTERPOLATED,interpolated[0])
                interpolated.size>1 -> GeocodeCheck(GeocodeStatus.MULTIPLE)
                else -> checked.maxWithOrNull(geocodeEvidence) ?: GeocodeCheck(GeocodeStatus.EMPTY)
            }
        }
        private fun componentIssue(components: JSONArray,field: GeocodeField,types: Set<String>,value: String): GeocodeIssue? {
            var present=false
            val canon=if(field==GeocodeField.NUMBER) AddressParser::canonNumber else AddressParser::canon
            val expected=canon(value)
            for(i in 0 until components.length()) {
                val o=components.optJSONObject(i) ?: continue
                val kinds=o.optJSONArray("types") ?: continue
                if((0 until kinds.length()).none { j -> kinds.optString(j) in types }) continue
                val names=listOf(o.optString("long_name"),o.optString("short_name")).map(canon)
                // Prefer the full number if Google supplies it; an abbreviated number cannot override it.
                if(field==GeocodeField.NUMBER) {
                    val full=names.firstOrNull { it.isNotEmpty() } ?: continue
                    if(expected==full) return null
                    present=true; continue
                }
                if(expected in names) return null
                if(names.any { it.isNotEmpty() }) present=true
            }
            return GeocodeIssue(field,missing=!present)
        }
        /** The components a verified result must match; the house number only when the alert carried one. */
        private fun componentIssues(components: JSONArray,c: Candidate,withNumber: Boolean): List<GeocodeIssue> = listOfNotNull(
            componentIssue(components,GeocodeField.STREET,setOf("route"),c.street),
            if(withNumber) componentIssue(components,GeocodeField.NUMBER,setOf("street_number"),c.number) else null,
            componentIssue(components,GeocodeField.CITY,setOf("locality","postal_town","sublocality","sublocality_level_1"),c.city),
            componentIssue(components,GeocodeField.COUNTRY,setOf("country"),"IL")
        )
        fun streetCheck(obj: JSONObject,c: Candidate): GeocodeCheck {
            when(obj.optString("status")) {
                "ZERO_RESULTS" -> return GeocodeCheck(GeocodeStatus.ZERO)
                "OVER_DAILY_LIMIT","OVER_QUERY_LIMIT" -> throw GeoFailure(Why.QUOTA)
                "REQUEST_DENIED" -> throw GeoFailure(Why.KEY)
                "OK" -> Unit
                else -> throw GeoFailure(Why.SERVICE)
            }
            val results=obj.optJSONArray("results") ?: throw GeoFailure(Why.SERVICE)
            val checked=(0 until results.length()).map { inspectStreet(results.getJSONObject(it),c) }
            val areas=checked.mapNotNull { it.area }.distinct()
            return when {
                areas.size==1 -> GeocodeCheck(GeocodeStatus.EXACT,area=areas[0])
                areas.size>1 -> GeocodeCheck(GeocodeStatus.MULTIPLE)
                else -> checked.maxWithOrNull(geocodeEvidence) ?: GeocodeCheck(GeocodeStatus.EMPTY)
            }
        }
        private fun inspectStreet(result: JSONObject,c: Candidate): GeocodeCheck {
            if(result.optBoolean("partial_match")) return GeocodeCheck(GeocodeStatus.PARTIAL)
            val types=result.optJSONArray("types")
            val kinds=(0 until (types?.length() ?: 0)).map { types!!.optString(it) }.toSet()
            // Only a named route is a street; a neighborhood or a city is not.
            if("route" !in kinds) return GeocodeCheck(GeocodeStatus.NOT_ROOFTOP)
            val geometry=result.optJSONObject("geometry") ?: return GeocodeCheck(GeocodeStatus.NOT_ROOFTOP)
            val components=result.optJSONArray("address_components") ?: JSONArray()
            val issues=componentIssues(components,c,withNumber=false)
            if(issues.isNotEmpty()) return GeocodeCheck(GeocodeStatus.COMPONENT,issues=issues)
            val box=geometry.optJSONObject("bounds") ?: geometry.optJSONObject("viewport") ?: return GeocodeCheck(GeocodeStatus.NOT_ROOFTOP)
            val ne=box.optJSONObject("northeast") ?: return GeocodeCheck(GeocodeStatus.COORDINATES)
            val sw=box.optJSONObject("southwest") ?: return GeocodeCheck(GeocodeStatus.COORDINATES)
            val north=ne.optDouble("lat",Double.NaN); val east=ne.optDouble("lng",Double.NaN)
            val south=sw.optDouble("lat",Double.NaN); val west=sw.optDouble("lng",Double.NaN)
            if(!north.isFinite() || !south.isFinite() || !east.isFinite() || !west.isFinite() || north<south || east<west)
                return GeocodeCheck(GeocodeStatus.COORDINATES)
            val centre=Point((north+south)/2,(east+west)/2)
            if(!centre.valid) return GeocodeCheck(GeocodeStatus.COORDINATES)
            return GeocodeCheck(GeocodeStatus.EXACT,area=StreetArea(centre,north,south,east,west))
        }
        fun trafficDuration(result: JSONObject): Double? {
            if (result.optJSONObject("fallbackInfo")?.length()?.let { it>0 } == true) return null
            val s=result.optJSONArray("routes")?.optJSONObject(0)?.optString("duration") ?: return null
            if (!Regex("[0-9]+(?:\\.[0-9]{1,9})?s").matches(s)) return null
            return s.dropLast(1).toDoubleOrNull()
        }
        fun exact(result: JSONObject,c: Candidate): Point? = inspect(result,c).point
        private fun inspectCrossing(result: JSONObject,c: Candidate,second: String): GeocodeCheck {
            val unknown=GeocodeCheck(GeocodeStatus.CROSSING_UNCONFIRMED)
            if(result.optBoolean("partial_match")) return GeocodeCheck(GeocodeStatus.PARTIAL)
            // A geometric center may be accepted only for the intersection feature itself, never for a route or area.
            fun kinds(item: JSONObject): Set<String> {
                val types=item.optJSONArray("types") ?: return emptySet()
                return (0 until types.length()).map(types::optString).toSet()
            }
            if(kinds(result)!=setOf("intersection")) return unknown
            val geometry=result.optJSONObject("geometry") ?: return unknown
            if(geometry.optString("location_type") !in setOf("ROOFTOP","GEOMETRIC_CENTER")) return unknown
            val components=result.optJSONArray("address_components") ?: return unknown
            val objects=(0 until components.length()).map { components.optJSONObject(it) ?: return unknown }
            fun componentsOf(kind: String)=objects.filter { kind in kinds(it) }
            fun longName(o: JSONObject)=o.optString("long_name").ifBlank { o.optString("short_name") }
            fun name(o: JSONObject)=AddressParser.canon(longName(o))
            val country=componentsOf("country").singleOrNull() ?: return unknown
            if(country.optString("short_name")!="IL") return unknown
            val city=componentsOf("locality").singleOrNull() ?: return unknown
            if(name(city)!=AddressParser.canon(c.city)) return unknown
            if(componentsOf("street_number").isNotEmpty()) return unknown
            val roads=componentsOf("route").map(::name)
            if(roads.size!=2 || roads.any(String::isEmpty) || roads.distinct().size!=2) return unknown
            val expectedFirst=listOfNotNull(c.street,AddressParser.locativeStreet(c.street)).map(AddressParser::canon).toSet()
            val expectedSecond=AddressParser.canon(second)
            if(expectedSecond !in roads || roads.filterNot { it==expectedSecond }.single() !in expectedFirst) return unknown
            val pt=point(geometry) ?: return GeocodeCheck(GeocodeStatus.COORDINATES)
            return GeocodeCheck(GeocodeStatus.CROSSING_EXACT,pt)
        }
        private fun point(geometry: JSONObject): Point? {
            val p=geometry.optJSONObject("location") ?: return null
            return Point(p.optDouble("lat"),p.optDouble("lng")).takeIf { it.valid }
        }
        private fun inspect(result: JSONObject,c: Candidate): GeocodeCheck {
            c.crossStreet?.let { return inspectCrossing(result,c,it) }
            if(result.optBoolean("partial_match")) return GeocodeCheck(GeocodeStatus.PARTIAL)
            val geometry=result.optJSONObject("geometry") ?: return GeocodeCheck(GeocodeStatus.NOT_ROOFTOP)
            val kind=geometry.optString("location_type")
            val components=result.optJSONArray("address_components") ?: JSONArray()
            val issues=componentIssues(components,c,withNumber=true)
            if(issues.isNotEmpty()) return GeocodeCheck(GeocodeStatus.COMPONENT,issues=issues)
            // An interpolated position on the named street at the matched number is used, and marked in the journal;
            // anything looser is not.
            if(kind!="ROOFTOP" && kind!="RANGE_INTERPOLATED") return GeocodeCheck(GeocodeStatus.NOT_ROOFTOP)
            val pt=point(geometry) ?: return GeocodeCheck(GeocodeStatus.COORDINATES)
            return GeocodeCheck(if(kind=="ROOFTOP") GeocodeStatus.EXACT else GeocodeStatus.INTERPOLATED,pt)
        }
    }
}

internal fun makeFilter(ctx: Context, config: Config,testReport: ((GeocodeDiagnostic)->Unit)?=null): Filter {
    val maps=GoogleMaps(ctx,config,testReport)
    return Filter(maps, { AndroidState.online(ctx) }, { AndroidState.origin(ctx,it) }, { maps.last })
}
