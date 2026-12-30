package il.yedidimfilter.app

import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.*
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.*
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.io.Writer
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class Entry(val id: Long,val time: Long,val title: String,val text: String,val address: String?,val p: Point?,
                          val seconds: Double?,val decision: String,val reason: String,val mistaken: Boolean)
internal class Log(ctx: Context): SQLiteOpenHelper(ctx,"private_history",null,1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY,tm INTEGER NOT NULL,title TEXT NOT NULL,text TEXT NOT NULL,address TEXT,lat REAL,lon REAL,seconds REAL,decision TEXT NOT NULL,reason TEXT NOT NULL,mistaken INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX events_tm ON events(tm)")
        db.execSQL("CREATE TABLE delivered(k TEXT PRIMARY KEY,tm INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int,newVersion: Int) = Unit
    private fun since()=System.currentTimeMillis()-30*86_400_000L
    fun prune() {
        writableDatabase.delete("events","tm<=?",arrayOf(since().toString()))
        writableDatabase.delete("delivered","tm<=?",arrayOf((System.currentTimeMillis()-7*86_400_000L).toString()))
    }
    fun seen(k: String) = readableDatabase.rawQuery("SELECT 1 FROM delivered WHERE k=?",arrayOf(k)).use { it.moveToFirst() }
    fun forget(k: String) { writableDatabase.delete("delivered","k=?",arrayOf(k)) }
    fun mark(k: String) { writableDatabase.insertWithOnConflict("delivered",null,ContentValues().apply {
        put("k",k); put("tm",System.currentTimeMillis()) },SQLiteDatabase.CONFLICT_REPLACE) }
    fun add(a: Alert,d: Decision,actual: String): Long = writableDatabase.insertOrThrow("events",null,ContentValues().apply {
        put("tm",System.currentTimeMillis()); put("title",a.title); put("text",a.text); put("address",d.address)
        put("lat",d.destination?.lat); put("lon",d.destination?.lon); put("decision",actual); put("reason",d.reason+(d.code?.let { " · אבחון: $it" } ?: ""))
    })
    fun mistake(id: Long) { writableDatabase.update("events",ContentValues().apply { put("mistaken",1) },"id=?",arrayOf(id.toString())) }
    private fun cursor(limit: String?)=readableDatabase.query("events",null,"tm>?",arrayOf(since().toString()),null,null,"tm DESC, id DESC",limit)
    private fun item(c: android.database.Cursor): Entry = Entry(c.getLong(0),c.getLong(1),c.getString(2),c.getString(3),c.getString(4),
        if(!c.isNull(5) && !c.isNull(6)) Point(c.getDouble(5),c.getDouble(6)) else null,
        if(!c.isNull(7)) c.getDouble(7) else null,c.getString(8),c.getString(9),c.getInt(10)==1)
    fun rows(page: Int): List<Entry> = cursor("${page.coerceAtLeast(0)*40},40").use { c -> buildList { while(c.moveToNext()) add(item(c)) } }
    fun export(out: Writer) {
        out.write("[\n"); var first=true
        cursor(null).use { c -> while(c.moveToNext()) {
            val e=item(c); if(!first) out.write(",\n"); first=false
            val o=JSONObject().put("זמן",java.time.Instant.ofEpochMilli(e.time).toString()).put("סוג",e.title).put("טקסט מקורי",e.text)
                .put("כתובת",e.address ?: JSONObject.NULL).put("החלטה",e.decision).put("סיבה",e.reason).put("סומן כטעות",e.mistaken)
            out.write(o.toString())
        } }; out.write("\n]\n")
    }
}

internal object Sounds {
    const val HEALTH="health-1"
    const val HEALTH_ID=910
    private val vibe=longArrayOf(0,500,200,500,200,600)
    private val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build()
    fun channels(ctx: Context) {
        val n=ctx.getSystemService(NotificationManager::class.java); val cfg=Config(ctx)
        fun add(id: String,name: String,uri: Uri) {
            n.createNotificationChannel(NotificationChannel(id,name,NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(uri,attrs); enableVibration(true); vibrationPattern=vibe
                lockscreenVisibility=Notification.VISIBILITY_PRIVATE
            })
        }
        add(cfg.eventChannel,"אירועים מידידים",cfg.sound ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        add(HEALTH,"תקלות במסנן",RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
    }
    fun audible(ctx: Context,id: String): Boolean {
        val ch=ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(id)
        return AndroidState.notifications(ctx) && ch!=null && ch.importance>=NotificationManager.IMPORTANCE_DEFAULT && ch.sound!=null && ch.shouldVibrate()
    }
    fun phoneAudible(ctx: Context): Boolean {
        val audio=ctx.getSystemService(android.media.AudioManager::class.java)
        val nm=ctx.getSystemService(NotificationManager::class.java)
        return audio.ringerMode==android.media.AudioManager.RINGER_MODE_NORMAL &&
            audio.getStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION)>0 &&
            nm.currentInterruptionFilter==NotificationManager.INTERRUPTION_FILTER_ALL
    }
    fun main(ctx: Context, page: String="home"): PendingIntent = PendingIntent.getActivity(ctx,if (page=="log") 802 else 801,
        Intent(ctx,MainActivity::class.java).putExtra("page",page).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun forward(ctx: Context,sbn: StatusBarNotification,a: Alert,d: Decision,trial: Boolean) {
        val target=d.address
        val heading=if (trial) "ניסיון: ${if(d.forward) "היה מועבר" else "היה מסונן"}" else "הועבר"
        val line=listOfNotNull(a.title.takeIf(String::isNotBlank),d.address,a.text.lineSequence().firstOrNull()?.take(150).takeIf { d.address==null }).joinToString("  •  ")
        val duration=d.seconds?.let { "זמן נסיעה משוער · Google Maps: ${formatMinutes(it)} דקות" } ?: "זמן נסיעה: לא נבדק"
        val source=d.forwardSourceLine(trial)
        val expanded=listOfNotNull(source,line,duration,"$heading: ${d.reason}").joinToString("\n")
        val n=Notification.Builder(ctx,Config(ctx).eventChannel).setSmallIcon(R.drawable.ic_alert).setContentTitle("התקבל אירוע מידידים")
            .setContentText("$line • $heading").setSubText(source).setStyle(Notification.BigTextStyle().bigText(expanded))
            .setCategory(Notification.CATEGORY_EVENT).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setOnlyAlertOnce(true)
            .setContentIntent(sbn.notification.contentIntent ?: main(ctx,"log"))
        if(!target.isNullOrBlank()) {
            val waze=Uri.Builder().scheme("https").authority("waze.com").path("ul").apply {
                val crossing=d.destination?.takeIf { d.intersection }
                if(crossing==null) appendQueryParameter("q",target)
                else appendQueryParameter("ll","${crossing.lat},${crossing.lon}")
                appendQueryParameter("navigate","yes")
            }.build()
            val i=Intent(ctx,NavigateActivity::class.java).setData(waze)
            n.addAction(Notification.Action.Builder(null,"ניווט בווייז",PendingIntent.getActivity(ctx,803,i,PendingIntent.FLAG_IMMUTABLE)).build())
        }
        ctx.getSystemService(NotificationManager::class.java).notify(sbn.key,911,n.build())
    }
    fun health(ctx: Context, issues: String) {
        val n=ctx.getSystemService(NotificationManager::class.java)
        val prior=ctx.getSharedPreferences("health",Context.MODE_PRIVATE)
        if(issues.isBlank()) { prior.edit().remove("prior").apply(); n.cancel(HEALTH_ID); return }
        if (!AndroidState.notifications(ctx)) return
        val same=prior.getString("prior", "")==issues
        val elapsed=System.currentTimeMillis()-prior.getLong("alerted",0L)
        if (same && elapsed in 0..3_599_999) return
        val msg="ייתכן שהתראות ידידים לא יצלצלו. $issues. פתח את המסנן ובדוק לפני השתקת ידידים."
        n.notify(HEALTH_ID,Notification.Builder(ctx,HEALTH).setSmallIcon(R.drawable.ic_alert).setContentTitle("מסנן ידידים דורש בדיקה")
            .setContentText(msg).setStyle(Notification.BigTextStyle().bigText(msg)).setCategory(Notification.CATEGORY_ERROR)
            .setContentIntent(main(ctx)).setAutoCancel(true).build())
        prior.edit().putString("prior",issues).putLong("alerted",System.currentTimeMillis()).apply()
    }
}
internal fun formatMinutes(s: Double)=String.format(java.util.Locale.forLanguageTag("he-IL"),"%.1f",s/60)

class NavigateActivity: Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val uri=intent.data
        if(uri?.scheme=="https" && uri.host=="waze.com" && uri.path=="/ul") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW,uri)) }
        }
        finish()
    }
}

internal object Health {
    fun schedule(ctx: Context) {
        val js=ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(112)==null) js.schedule(JobInfo.Builder(112,ComponentName(ctx,HealthJob::class.java)).setPeriodic(900_000L).setPersisted(true).build())
    }
    fun check(ctx: Context, countDisconnect: Boolean=true) {
        Sounds.channels(ctx)
        val cfg=Config(ctx); val listener=AndroidState.listening(ctx)
        if (!cfg.enabled) { Sounds.health(ctx,""); return }
        if(listener && !YedidimListener.connected) runCatching { NotificationListenerService.requestRebind(AndroidState.listener(ctx)) }
        val issues=buildList {
            if(!listener) add("אין גישה להתראות") else if(countDisconnect && !YedidimListener.connected) add("שירות ההאזנה מנותק")
            if (!AndroidState.location(ctx) || !AndroidState.background(ctx)) add("חסר מיקום מדויק כל הזמן")
            if (!AndroidState.battery(ctx)) add("חיסכון בסוללה עלול לעצור את המסנן")
            if (!Sounds.audible(ctx,cfg.eventChannel)) add("צליל או רטט באירועים מושבתים")
            if (!Sounds.phoneAudible(ctx)) add("צליל המכשיר מושתק או שנא לא להפריע פעיל")
            if (cfg.pkg.isBlank()) add("לא נבחר יישום מקור")
        }.joinToString(" • ")
        Sounds.health(ctx,issues)
    }
}
class HealthJob: JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Health.check(this)
        AndroidState.io.execute { try { Log(this).use { it.prune() } } finally { jobFinished(p,false) } }
        return true
    }
    override fun onStopJob(p: JobParameters)=true
}
class BootReceiver: BroadcastReceiver() {
    override fun onReceive(ctx: Context,intent: Intent) {
        if(intent.action!=Intent.ACTION_BOOT_COMPLETED && intent.action!=Intent.ACTION_MY_PACKAGE_REPLACED) return
        Health.schedule(ctx); Health.check(ctx,false)
    }
}

class YedidimListener: NotificationListenerService() {
    companion object { @Volatile var connected=false; private set }
    private val main=Handler(Looper.getMainLooper())
    private val workers=ThreadPoolExecutor(3,3,30,TimeUnit.SECONDS,ArrayBlockingQueue(24))
    private val deadlines=ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy=true }
    private val log by lazy { Log(this) }
    private val cfg by lazy { Config(this) }
    private val active=mutableMapOf<String,Ticket>()
    private val finished=mutableSetOf<String>()
    private val suppressed=mutableMapOf<String,Pair<Long,Alert>>()
    private val disconnection=Runnable { Health.check(this) }
    private class Ticket(val source: StatusBarNotification, var last: StatusBarNotification,val alert: Alert,val trial: Boolean,val elapsed: Long,val rules: List<Any?>) {
        val done=AtomicBoolean(false)
        var expire: ScheduledFuture<*>?=null
        var task: Future<*>?=null
        var lock: PowerManager.WakeLock?=null
    }
    override fun onListenerConnected() {
        connected=true
        try { Watch.connected(this); main.removeCallbacks(disconnection); Health.schedule(this); Health.check(this) }
        catch(t: Throwable) { Guard.record(this,t) }
        // Recover fresh notifications only, never a backlog of old calls after an outage.
        runCatching { activeNotifications }.getOrNull()?.filter { System.currentTimeMillis()-it.postTime in 0..120_000 }?.forEach(::onNotificationPosted)
    }
    override fun onListenerDisconnected() {
        connected=false
        active.values.toList().forEach { finish(it,Decision(Why.HEALTH,AddressParser.parse(it.alert.text).lastOrNull()?.display)) }
        if(cfg.enabled && AndroidState.listening(this)) runCatching { requestRebind(AndroidState.listener(this)) }
        main.removeCallbacks(disconnection); main.postDelayed(disconnection,7_000)
    }
    override fun onDestroy() {
        connected=false; workers.shutdownNow(); deadlines.shutdownNow(); main.removeCallbacksAndMessages(null)
        active.values.forEach { t -> runCatching { t.lock?.takeIf { it.isHeld }?.release() } }
        super.onDestroy()
    }
    override fun onNotificationRemoved(s: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        if(s.packageName!=cfg.pkg) return
        if (reason==REASON_LISTENER_CANCEL || reason==REASON_LISTENER_CANCEL_ALL) {
            suppressed[s.key]=SystemClock.elapsedRealtime() to capture(s)
        }
        active.remove(s.key)?.let { t -> t.done.set(true); t.task?.cancel(true); t.expire?.cancel(false); runCatching { t.lock?.takeIf { it.isHeld }?.release() } }
        finished.remove(s.key)
        runCatching { log.forget(s.key) }
    }
    private fun capture(s: StatusBarNotification): Alert {
        val e=s.notification.extras
        val title=e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val short=e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big=e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines=e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n").orEmpty()
        val main=if(big.isNotBlank()) big else short
        val text=listOf(main,short.takeUnless { it.isBlank() || main.contains(it) },lines.takeUnless { it.isBlank() || main.contains(it) })
            .filterNotNull().distinct().joinToString("\n")
        return Alert(title,text)
    }
    override fun onNotificationPosted(s: StatusBarNotification) {
        try { posted(s) } catch(t: Throwable) { Guard.record(this,t); forwardUnreadable(s) }
    }
    /** An unexpected failure must never lose the alert: it is forwarded instead. */
    private fun forwardUnreadable(s: StatusBarNotification) {
        runCatching {
            val a=capture(s)
            val t=Ticket(s,s,a,cfg.trial,SystemClock.elapsedRealtime(),cfg.rulesStamp())
            active[s.key]=t; finish(t,Decision(Why.ERROR))
        }
    }
    private fun posted(s: StatusBarNotification) {
        runCatching { Watch.note(this,s.packageName,cfg.pkg) }
        if(!cfg.enabled || cfg.pkg.isEmpty() || s.packageName!=cfg.pkg || s.packageName==packageName) return
        // Android group summaries are envelopes, not the individual event. Forward if this is the only event-like notification.
        if((s.notification.flags and Notification.FLAG_GROUP_SUMMARY)!=0 && runCatching { activeNotifications.any {
                it.key!=s.key && it.groupKey==s.groupKey && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY)==0
            } }.getOrDefault(false)) return
        val stamp=SystemClock.elapsedRealtime()
        suppressed.entries.removeAll { stamp-it.value.first>60_000 }
        if(suppressed[s.key]?.second==capture(s)) return
        if(s.key in finished || runCatching { log.seen(s.key) }.getOrDefault(false)) return
        active[s.key]?.let { t ->
            t.last=s
            val now=capture(s)
            if(now!=t.alert) finish(t,Decision(Why.HEALTH,AddressParser.parse(now.text).lastOrNull()?.display,detail="ההתראה עודכנה בזמן הבדיקה"))
            return
        }
        val started=SystemClock.elapsedRealtime()
        val a=capture(s); val t=Ticket(s,s,a,cfg.trial,started,cfg.rulesStamp())
        active[s.key]=t
        try { t.lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"yedidim:decision").apply { setReferenceCounted(false); acquire(16_000L) } } catch (_: Exception) {}
        if(a.text.length+a.title.length > 24_000) { finish(t,Decision(Why.ADDRESS,detail="תוכן ארוך מהרגיל")); return }
        val words=cfg.words
        Filter.urgent(a,words)?.let {
            finish(t,Decision(Why.WORD,AddressParser.parse(a.text).lastOrNull()?.display,detail=it)); return
        }
        try {
            val deadline=Deadline({ SystemClock.elapsedRealtime() },15_000-(SystemClock.elapsedRealtime()-started))
            t.expire=deadlines.schedule({ main.post { finish(t,Decision(Why.TIME,AddressParser.parse(a.text).lastOrNull()?.display)) } },
                (15_000-(SystemClock.elapsedRealtime()-started)).coerceAtLeast(0),TimeUnit.MILLISECONDS)
            val zones=cfg.zones; val minutes=cfg.minutes; val aliases=cfg.venueAliases; val quiet=cfg.quietNow()
            t.task=workers.submit {
                val outcome=makeFilter(this,cfg).decide(a,words,zones,minutes,deadline,venueAliases=aliases,quiet=quiet,white=cfg.whiteList,black=cfg.blackList)
                main.post { finish(t,outcome) }
            }
        } catch (_: RejectedExecutionException) { finish(t,Decision(Why.BUSY)) }
          catch (_: Exception) { finish(t,Decision(Why.ERROR)) }
    }
    private fun finish(t: Ticket,outcome: Decision) {
        try { finishGuarded(t,outcome) } catch(e: Throwable) { Guard.record(this,e) }
    }
    private fun finishGuarded(t: Ticket,outcome: Decision) {
        if(!t.done.compareAndSet(false,true)) return
        var s=t.last
        active.remove(s.key); t.expire?.cancel(false); t.task?.cancel(true)
        try {
            if(!cfg.enabled || cfg.pkg!=s.packageName) return
            finished.add(s.key)
            val elapsed=SystemClock.elapsedRealtime()-t.elapsed
            val noSuppress=!connected || !AndroidState.listening(this) || !AndroidState.location(this) || !AndroidState.background(this) ||
                !AndroidState.battery(this) || !Sounds.audible(this,cfg.eventChannel) || !Sounds.audible(this,Sounds.HEALTH) || !AndroidState.online(this) ||
                !Sounds.phoneAudible(this) || cfg.rulesStamp()!=t.rules
            var d=when {
                elapsed>=15_000 && !outcome.forward -> outcome.copy(why=Why.TIME,detail=null)
                !outcome.forward && (noSuppress || capture(s)!=t.alert) -> outcome.copy(why=Why.HEALTH,detail=null)
                else -> outcome
            }
            val trial=t.trial || cfg.trial
            if (!d.forward && !trial) {
                val current=runCatching { getActiveNotifications(arrayOf(s.key))?.singleOrNull() }.getOrNull()
                if(current==null) d=Decision(Why.HEALTH,d.address,detail="לא ניתן היה לאמת את ההתראה המקורית")
                else if(capture(current)!=t.alert) {
                    val latest=capture(current)
                    d=Decision(Why.HEALTH,AddressParser.parse(latest.text).lastOrNull()?.takeIf { it.crossStreet==null }?.display,detail="ההתראה השתנתה בזמן הבדיקה")
                    s=current
                }
            }
            val now=capture(s)
            if (!d.forward && !trial) {
                try {
                    log.add(now,d,"סונן")
                    log.mark(s.key)
                    cancelNotification(s.key)
                    return
                } catch (_: Exception) { d=d.copy(why=Why.ERROR,detail="ההתראה המקורית נשמרה") }
            }
            var actual=if(trial) "ניסיון: ${if(d.forward) "היה מועבר" else "היה מסונן"}" else "הועבר"
            if (!AndroidState.notifications(this)) actual="המקור נשמר: אין הרשאת התראות למסנן"
            else if (runCatching { Sounds.forward(this,s,now,d,trial) }.isFailure) actual="המקור נשמר: לא ניתן לשלוח התראה"
            runCatching { log.add(now,d,actual); log.mark(s.key) }
        } finally { runCatching { t.lock?.takeIf { it.isHeld }?.release() } }
    }
}
