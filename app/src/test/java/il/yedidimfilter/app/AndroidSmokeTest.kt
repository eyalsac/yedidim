package il.yedidimfilter.app


import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.StringWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],qualifiers="he-rIL-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidSmokeTest {
    @Test fun opensInRtlTrialAndNavigatesAllFiveScreens() {
        // create/start/resume keeps the same UI without attaching the decor view, whose vsync loop can idle forever.
        val activity=Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
        val root=activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertEquals(View.LAYOUT_DIRECTION_RTL,root.layoutDirection)
        assertTrue(il.yedidimfilter.app.Config(activity).trial)
        assertFalse(il.yedidimfilter.app.Config(activity).enabled)
        visit(activity,"home","מסנן ידידים")
        visit(activity,"settings","בחר אפליקציית מקור")
        visit(activity,"zones","צייר אזור חדש")
        click(activity,"צייר אזור חדש")
        snapshot(activity,"zone-editor")
        Log(activity).use { it.add(Alert("פנצ'ר","דוגמה סינתטית, עיר בדיקה"),Decision(Why.ADDRESS),"ניסיון: היה מועבר") }
        visit(activity,"log","ייצא עותק JSON")
        var ready=false
        repeat(25) {
            ready=ready || all(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().any { it.text.contains("דוגמה סינתטית") }
            if(!ready) { pumpDue(); Thread.sleep(25) }
        }
        assertTrue(ready)
        snapshot(activity,"log")
        visit(activity,"test","הטקסט המלא")
    }
    @Test fun venueAliasesAreLocalAndCanBeConfirmedEditedAndRemoved() {
        val a=Robolectric.buildActivity(MainActivity::class.java,Intent().putExtra("page","settings")).setup().get()
        val cfg=il.yedidimfilter.app.Config(a)
        assertTrue(cfg.venueAliases.isEmpty())
        click(a,"ניהול שמות מקומות")
        click(a,"הדבק הצעות לבדיקה")
        fun dialog()=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        fun inputs(d:android.app.AlertDialog)=all(d.window!!.decorView).filterIsInstance<android.widget.EditText>()
        fun confirm(d:android.app.AlertDialog) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick())
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        val paste=dialog()
        inputs(paste).single().setText("מרכז הדוגמה | עיר בדיקה | שדרת הדוגמה 25")
        confirm(paste)
        assertTrue(cfg.venueAliases.isEmpty())
        val review=dialog(); assertNotSame(paste,review)
        confirm(review)
        assertEquals("25",il.yedidimfilter.app.Config(a).venueAliases.single().address.number)
        snapshot(a,"venue-aliases")
        click(a,"ערוך")
        val edit=dialog()
        inputs(edit)[2].setText("שדרת הבדיקה 79")
        confirm(edit)
        assertEquals("79",cfg.venueAliases.single().address.number)
        click(a,"הסר")
        assertEquals(1,cfg.venueAliases.size)
        confirm(dialog())
        assertTrue(cfg.venueAliases.isEmpty())
    }
    @Test fun quietHoursAreStoredOnTheDeviceAndDefaultToOff() {
        val a=Robolectric.buildActivity(MainActivity::class.java,Intent().putExtra("page","settings")).setup().get()
        val cfg=il.yedidimfilter.app.Config(a)
        assertFalse(cfg.quietEnabled)
        assertFalse(cfg.quietNow(3*60))
        cfg.quietEnabled=true; cfg.quietStart=23*60; cfg.quietEnd=6*60+30
        val stored=il.yedidimfilter.app.Config(a)
        assertTrue(stored.quietEnabled); assertTrue(stored.quietNow(2*60)); assertFalse(stored.quietNow(12*60))
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<TextView>().any { it.text.contains("שעות שקט") })
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<Button>().any { it.text=="משעה 23:00" })
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<Button>().any { it.text=="עד 06:30" })
        snapshot(a,"settings-quiet")
    }
    @Test fun mainRoadsAreStoredOnTheDeviceAndStartEmpty() {
        val a=Robolectric.buildActivity(MainActivity::class.java,Intent().putExtra("page","settings")).setup().get()
        val cfg=il.yedidimfilter.app.Config(a)
        assertTrue(cfg.mainRoads.isEmpty())
        cfg.mainRoads=listOf("ציר א׳","ציר ב׳")
        assertEquals(listOf("ציר א׳","ציר ב׳"),il.yedidimfilter.app.Config(a).mainRoads)
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<TextView>().any { it.text.contains("צירים ראשיים") })
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<Button>().any { it.text=="שמור צירים" })
        snapshot(a,"settings-roads",scrollToBottom=true)
    }
    @Test fun theListenerWatchCountsWhatActuallyArrived() {
        val a=Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Watch.clear(a)
        Watch.note(a,"com.example.other","il.yedidimfilter.app")
        Watch.note(a,"com.example.other","il.yedidimfilter.app")
        Watch.note(a,"il.yedidimfilter.app","il.yedidimfilter.app")
        assertEquals(3,Watch.total(a)); assertEquals(1,Watch.matched(a))
        assertTrue(Watch.recent(a).any { it.pkg=="com.example.other" && it.count==2 })
        assertTrue(all(a.findViewById(android.R.id.content)).filterIsInstance<TextView>().any { it.text.contains("אבחון קריאה") })
        Watch.clear(a); assertEquals(0,Watch.total(a))
    }
    @Test fun aRecordedCrashIsShownOnTheHomeScreenInsteadOfClosingTheApp() {
        val a=Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Guard.clear(a)
        Guard.record(a,IllegalStateException("תקלת בדיקה"))
        assertTrue(Guard.last(a).contains("תקלת בדיקה"))
        val b=Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(all(b.findViewById(android.R.id.content)).filterIsInstance<TextView>().any { it.text.contains("דוח תקלה אחרונה") })
        Guard.clear(b); assertTrue(Guard.last(b).isEmpty())
    }
    @Test fun everyStoredSettingCanBeReadBackByTheRulesStamp() {
        val a=Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val cfg=il.yedidimfilter.app.Config(a)
        cfg.enabled=true; cfg.trial=false; cfg.minutes=7; cfg.words=listOf("א","ב")
        cfg.quietEnabled=true; cfg.quietStart=60; cfg.quietEnd=120
        cfg.mainRoads=listOf("ציר א׳"); cfg.pkg="com.example.other"
        val stamp=cfg.rulesStamp()
        assertEquals(9,stamp.size)
        assertTrue(stamp.contains(true))
        assertTrue(stamp.contains(7))
    }
    @Test fun testEditorRunsUrgentPathWithoutSendingANotification() {
        val a=Robolectric.buildActivity(MainActivity::class.java,Intent().putExtra("page","test")).setup().get()
        val root=a.findViewById<View>(android.R.id.content)
        val edits=all(root).filterIsInstance<android.widget.EditText>()
        edits[0].setText("ילד לכוד"); edits[1].setText("אירוע לבדיקה")
        all(root).filterIsInstance<Button>().first { it.text=="בדוק" }.performClick()
        var seen=false
        repeat(25) {
            seen=seen || all(root).filterIsInstance<TextView>().any { it.text.contains("מילת חירום") }
            if(!seen) { pumpDue(); Thread.sleep(25) }
        }
        assertTrue(seen)
        val manager=a.getSystemService(android.app.NotificationManager::class.java)
        assertEquals(0,manager.activeNotifications.size)
    }
    @Test fun diagnosticScreenRendersSafeMockProviderReasons() {
        val a=Robolectric.buildActivity(MainActivity::class.java,Intent().putExtra("page","test")).setup().get()
        val root=a.findViewById<View>(android.R.id.content)
        val edits=all(root).filterIsInstance<android.widget.EditText>()
        edits[0].setText("פנצ׳ר (בדיקה)"); edits[1].setText("רחוב שדרת הדוגמה 25, עיר בדיקה, ישראל")
        val canned=listOf(GeocodeDiagnostic(GeocodeStatus.ZERO) to "geocode-no-result",
            GeocodeDiagnostic(GeocodeStatus.COMPONENT,listOf(GeocodeIssue(GeocodeField.CITY,true))) to "geocode-component",
            GeocodeDiagnostic(GeocodeStatus.MULTIPLE) to "geocode-ambiguous",
            GeocodeDiagnostic(GeocodeStatus.INTERPOLATED) to "geocode-interpolated")
        for((status,shot) in canned) {
            a.testFilterOverride={ report -> Filter(object: MapProvider {
                override fun locate(candidates:List<Candidate>,limit:Deadline):Pair<Candidate,Point>? { report(status); return null }
                override fun drivingSeconds(from:Point,to:Point,limit:Deadline):Double? = error("must not calculate a route")
            },{true},{error("must not get location")}) }
            assertEquals(true,all(root).filterIsInstance<Button>().first { it.text=="בדוק" }.performClick())
            var result=""
            repeat(35) {
                result=all(root).filterIsInstance<TextView>().firstOrNull { it.text.contains(status.label) }?.text?.toString().orEmpty()
                if(result.isEmpty()) { pumpDue(); Thread.sleep(18) }
            }
            assertTrue(result.contains("זמן הנסיעה לא נבדק")); assertFalse(result.contains("Google Maps:"))
            assertEquals(true,all(root).filterIsInstance<Button>().first { it.text=="העתק אבחון בלבד" }.performClick())
            val clipboard=a.getSystemService(android.content.ClipboardManager::class.java)
            val copied=clipboard.primaryClip!!.getItemAt(0).text.toString()
            assertTrue(copied.contains(status.label)); assertTrue(copied.contains("זמן הנסיעה לא נבדק"))
            assertFalse(copied.contains("שדרת הדוגמה")); assertFalse(copied.contains("עיר בדיקה"))
            snapshot(a,shot,scrollToBottom=true)
        }
        assertEquals(0,a.getSystemService(android.app.NotificationManager::class.java).activeNotifications.size)
    }
    @Test fun exactGoogleResultNeedsRooftopAndMatchingAddress() {
        val source=Candidate("אלמוני","10","עיר בדיקה")
        fun component(type:String,long:String,short:String=long)=JSONObject().put("types",org.json.JSONArray().put(type)).put("long_name",long).put("short_name",short)
        val components=org.json.JSONArray().put(component("route","אלמוני")).put(component("street_number","10"))
            .put(component("locality","עיר בדיקה")).put(component("country","ישראל","IL"))
        val geom=JSONObject().put("location_type","ROOFTOP").put("location",JSONObject().put("lat",1.77).put("lng",2.22))
        val fixture=JSONObject().put("geometry",geom).put("address_components",components)
        assertEquals(Point(1.77,2.22),GoogleMaps.exact(fixture,source))
        assertNull(GoogleMaps.exact(fixture,source.copy(number="11")))
        assertNull(GoogleMaps.exact(fixture,source.copy(city="יישוב אחר")))
        fixture.put("partial_match",true); assertNull(GoogleMaps.exact(fixture,source))
        fixture.put("partial_match",false); geom.put("location_type","RANGE_INTERPOLATED"); assertEquals(Point(1.77,2.22),GoogleMaps.exact(fixture,source))
        geom.put("location_type","APPROXIMATE"); assertNull(GoogleMaps.exact(fixture,source))
    }
    @Test fun journalKeepsLocalGeocodedPointButExcludesItAndEtaFromExport() {
        val ctx=RuntimeEnvironment.getApplication()
        Log(ctx).use { l ->
            val e=l.add(Alert("פנצ'ר","טקסט מקורי לדוגמה"),Decision(Why.FAR,"אלמוני 10, עיר בדיקה, ישראל",Point(1.77,2.22),712.0),"סונן")
            l.mistake(e)
            val row=l.rows(0).single()
            assertEquals(Point(1.77,2.22),row.p); assertNull(row.seconds); assertTrue(row.mistaken)
            val coded=l.add(Alert("פנצ'ר","טקסט מקורי נוסף"),Decision(Why.PLACE,code="התאמה חלקית"),"הועבר")
            assertTrue(l.rows(0).first { it.id==coded }.reason.contains("אבחון: התאמה חלקית"))
            val output=StringWriter(); l.export(output); val text=output.toString()
            assertTrue(text.contains("טקסט מקורי לדוגמה")); assertTrue(text.contains("סומן כטעות"))
            assertFalse(text.contains("1.77"));assertFalse(text.contains("712"))
            assertFalse(l.seen("sbn")); l.mark("sbn"); assertTrue(l.seen("sbn"));l.forget("sbn");assertFalse(l.seen("sbn"))
        }
    }
    @Test fun notificationListenerReadsBigTextAndDoesNotRingTwiceForTheSameSourceKey() {
        val ctx=RuntimeEnvironment.getApplication()
        val cfg=il.yedidimfilter.app.Config(ctx)
        cfg.pkg="org.example.yedidim.fixture"; cfg.enabled=true; cfg.trial=true
        val listener=Robolectric.buildService(YedidimListener::class.java).create().get()
        val nm=ctx.getSystemService(android.app.NotificationManager::class.java)
        Sounds.channels(ctx)
        val note=android.app.Notification.Builder(ctx,cfg.eventChannel)
            .setContentTitle("אירוע לבדיקה").setContentText("באלמוני 10, עיר בדיקה, ישראל")
            .setStyle(android.app.Notification.BigTextStyle().bigText("באלמוני 10, עיר בדיקה, ישראל. בהמשך נכתב: ילד לכוד"))
            .setSmallIcon(R.drawable.ic_alert).build()
        fun source()=android.service.notification.StatusBarNotification(cfg.pkg,cfg.pkg,512,"fixture",10031,1001,0,note,
            android.os.Process.myUserHandle(),System.currentTimeMillis())
        listener.onNotificationPosted(source()); listener.onNotificationPosted(source())
        val emitted=nm.activeNotifications.filter { it.id==911 }
        assertEquals(1,emitted.size)
        val b=emitted.single().notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
        val sub=emitted.single().notification.extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT).toString()
        assertEquals("מקור ההעברה: מילת חירום",sub)
        assertTrue(b.startsWith("מקור ההעברה: מילת חירום\n")); assertTrue(b.contains("ניסיון"))
        Log(ctx).use { l ->
            val e=l.rows(0).single()
            assertTrue(e.text.contains("ילד לכוד")); assertTrue(e.decision.startsWith("ניסיון"))
        }
    }
    private fun click(a: MainActivity,title: String) {
        all(a.findViewById(android.R.id.content)).filterIsInstance<Button>().first { it.text==title }.performClick()
    }
    // An unbounded Looper.idle() can park forever in the paused message queue (vsync); run a bounded number of tasks.
    private fun pump(tasks: Int=50) {
        val looper=Shadows.shadowOf(Looper.getMainLooper())
        repeat(tasks) {
            if(looper.nextScheduledTaskTime.isZero) return
            looper.runOneTask()
        }
    }
    // Only the tasks that are due now: idleFor(1ms) cannot reach a delayed timeout, and unlike idle() it cannot park.
    private fun pumpDue(rounds: Int=5) {
        val looper=Shadows.shadowOf(Looper.getMainLooper())
        repeat(rounds) { looper.idleFor(java.time.Duration.ofMillis(1)) }
    }
    private fun visit(a: MainActivity,page: String, marker: String) {
        val tab=mapOf("home" to "ראשי","settings" to "הגדרות","zones" to "אזורים","log" to "יומן","test" to "בדיקה").getValue(page)
        click(a,tab)
        pump()
        val view=a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertTrue(all(view).filterIsInstance<TextView>().any { it.text.toString().contains(marker) })
        snapshot(a,page)
    }
    private fun snapshot(a:MainActivity,page:String,scrollToBottom: Boolean=false) {
        val view=a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val folder=System.getProperty("yd.screens") ?: return
        val px=a.resources.displayMetrics.density
        val width=(360*px).toInt(); val height=(800*px).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        view.layout(0,0,width,height)
        if(scrollToBottom) all(view).filterIsInstance<android.widget.ScrollView>().single().scrollTo(0,(180*px).toInt())
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap)); val file=File(folder,"yedidim-$page.png"); file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bitmap.recycle()
    }
    private fun all(v: View): List<View> = listOf(v) + if(v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
}
