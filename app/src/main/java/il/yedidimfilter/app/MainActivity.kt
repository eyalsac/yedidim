package il.yedidimfilter.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private val INK=Color.rgb(37,31,33)
private val SECONDARY=Color.rgb(88,82,84)
private val SAND=Color.rgb(244,239,236)
private val TEAL=Color.rgb(0,97,79)
private val PALE=Color.rgb(220,239,231)
private val RED=Color.rgb(169,38,48)

class MainActivity: Activity() {
    private lateinit var cfg: Config
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var panelScroll: ScrollView
    private var openStreetSection=false
    private var aliasesOpen=false
    private var page="home"
    private var journalPage=0
    private var zoneEdit: Int?=null
    private var generation=0
    private var livePage=false
    internal var testFilterOverride: (((GeocodeDiagnostic)->Unit)->Filter)?=null
    private val screenIds=listOf("home","settings","zones","log","test")
    private val tabs=listOf("ראשי","הגדרות","אזורים","יומן","בדיקה")
    private val appUri get()=Uri.parse("package:$packageName")
    private val unit by lazy { resources.displayMetrics.density }
    private fun dp(x: Int)=(x*unit+0.5f).toInt()
    override fun attachBaseContext(base: Context) {
        val cfg=android.content.res.Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag("he-IL"))
        super.attachBaseContext(base.createConfigurationContext(cfg))
    }
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        cfg=Config(this)
        page=saved?.getString("page") ?: intent.getStringExtra("page")?.takeIf { it in screenIds } ?: "home"
        if(Build.VERSION.SDK_INT>=30) window.setDecorFitsSystemWindows(false)
        zoneEdit=saved?.takeIf { page=="zones" && it.containsKey("zoneEdit") }?.getInt("zoneEdit")?.takeIf { it==-1 || it in cfg.zones.indices }
        render()
        Health.schedule(this)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); show(i.getStringExtra("page")?.takeIf { it in screenIds } ?: "home") }
    override fun onSaveInstanceState(s: Bundle) { s.putString("page",page); zoneEdit?.let { s.putInt("zoneEdit",it) }; super.onSaveInstanceState(s) }
    override fun onResume() {
        super.onResume(); Sounds.channels(this); Health.check(this,false)
        // After an update Android often keeps the grant but leaves the listener unbound; ask for a rebind.
        if(AndroidState.listening(this) && !YedidimListener.connected) runCatching {
            android.service.notification.NotificationListenerService.requestRebind(AndroidState.listener(this))
        }
        if(page=="home") render()
    }
    private fun show(which: String) { if(page!=which) { zoneEdit=null; livePage=false }; aliasesOpen=false; page=which; render() }
    private fun background(color: Int, round: Int=18, stroke: Int=Color.TRANSPARENT)=GradientDrawable().apply {
        setColor(color); cornerRadius=dp(round).toFloat(); if(stroke!=Color.TRANSPARENT) setStroke(dp(1),stroke)
    }
    private fun col()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; layoutDirection=View.LAYOUT_DIRECTION_RTL }
    private fun marginTop(v: View,amount: Int) { (v.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin=dp(amount); v.layoutParams=it } }
    private fun add(to: LinearLayout,v: View,top: Int=0, height: Int=-2) { to.addView(v,LinearLayout.LayoutParams(-1,height).apply { topMargin=dp(top) }) }
    private fun text(s: CharSequence, size: Float=16f, color: Int=INK,bold: Boolean=false): TextView = TextView(this).apply {
        text=s; textSize=size; setTextColor(color); gravity=Gravity.START; textDirection=View.TEXT_DIRECTION_FIRST_STRONG_RTL
        if(bold) setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL)); setLineSpacing(dp(3).toFloat(),1f)
    }
    private fun button(s: String, primary: Boolean=false, action: () -> Unit)=Button(this).apply {
        text=s; textSize=15f; isAllCaps=false; setTextColor(if(primary) Color.WHITE else TEAL)
        minHeight=dp(48); minimumHeight=dp(48); minWidth=0; minimumWidth=0; setPadding(dp(12),dp(8),dp(12),dp(8))
        background=background(if(primary) TEAL else PALE,12)
        setOnClickListener { action() }
    }
    private fun card(title: String?=null): LinearLayout=col().also { box ->
        box.background=background(Color.WHITE,20); box.setPadding(dp(17),dp(16),dp(17),dp(17)); add(content,box,12)
        if(title!=null) add(box,text(title,21f,INK,true))
    }
    private fun paragraph(to: LinearLayout,s: CharSequence,top: Int=8) { add(to,text(s,15f,SECONDARY),top) }
    private fun smallHeading(to: LinearLayout,s: String,top: Int=16) { add(to,text(s,15f,INK,true),top) }
    private fun field(to: LinearLayout, label: String,value: String="",type: Int=InputType.TYPE_CLASS_TEXT,multi: Boolean=false,forceLtr: Boolean=false): EditText {
        smallHeading(to,label)
        return EditText(this).apply {
            inputType=type or (if(multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0); setSingleLine(!multi)
            setText(value); textSize=16f; setTextColor(INK); minHeight=dp(if(multi) 76 else 48)
            setPadding(dp(11),dp(10),dp(11),dp(10)); background=background(Color.rgb(249,247,246),10,Color.rgb(225,220,219))
            gravity=Gravity.TOP or Gravity.START; if(forceLtr) { layoutDirection=View.LAYOUT_DIRECTION_LTR; textDirection=View.TEXT_DIRECTION_LTR }
            add(to,this,5)
        }
    }
    private fun toggle(to: LinearLayout,title: String,checked: Boolean,description: String, action: (Switch,Boolean)->Unit) {
        val sw=Switch(this).apply { text=title; textSize=17f; setTextColor(INK); minHeight=dp(48); isChecked=checked; setOnCheckedChangeListener { v, b -> action(v as Switch,b) } }
        add(to,sw,5); paragraph(to,description,0)
    }
    private fun header(title: String, subtitle: String) { add(content,text(title,30f,INK,true),4); paragraph(content,subtitle,5) }
    private fun render() {
        try { renderPage() } catch(t: Throwable) { Guard.record(this,t); fallback(t) }
    }
    /** If drawing a screen fails, the app still opens and hands us the stack trace. */
    private fun fallback(t: Throwable) {
        runCatching {
            val box=col().apply { setPadding(dp(16),dp(24),dp(16),dp(16)) }
            add(box,text("המסנן נתקל בתקלה",20f,RED,true))
            add(box,text("ההתראות ממשיכות לעבור. אפשר להעתיק את דוח התקלה ולשלוח אותו.",15f,SECONDARY),8)
            add(box,text(android.util.Log.getStackTraceString(t).take(1500),12f,SECONDARY),8)
            add(box,button("העתק דוח תקלה") { copyText(android.util.Log.getStackTraceString(t)) },10)
            add(box,button("נסה שוב",true) { render() },8)
            setContentView(box)
        }
    }
    private fun copyText(s: String) {
        runCatching {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("מסנן ידידים",s))
            toast("הועתק")
        }
    }
    private fun renderPage() {
        generation++
        root=col().apply { setBackgroundColor(SAND); isFocusableInTouchMode=true }
        if(Build.VERSION.SDK_INT>=30) root.setOnApplyWindowInsetsListener { v, inset ->
            val b=inset.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(b.left,b.top,b.right,b.bottom); inset
        }
        val logo=TextView(this).apply { text="מסנן ידידים"; textSize=18f; setTypeface(null,Typeface.BOLD); setTextColor(TEAL); gravity=Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(20),0,dp(20),0) }
        add(root,logo,0,dp(42))
        val nav=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; layoutDirection=View.LAYOUT_DIRECTION_RTL; setPadding(dp(12),0,dp(12),dp(7)) }
        screenIds.forEachIndexed { i,id ->
            val current=id==page
            val btn=button(tabs[i],current) { show(id) }.apply {
                textSize=13f; setPadding(0,0,0,0); minHeight=dp(48); minimumHeight=dp(48); isSelected=current
                if(!current) background=background(Color.WHITE,10)
                contentDescription=tabs[i]+ if(current) ", המסך הנוכחי" else ""
            }
            nav.addView(btn,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginStart=dp(3); marginEnd=dp(3) })
        }
        add(root,nav)
        val scroll=ScrollView(this).apply { isFillViewport=true; clipToPadding=false }
        panelScroll=scroll
        content=col().apply { setPadding(dp(16),dp(8),dp(16),dp(26)); clipToPadding=false }
        scroll.addView(content); root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root); root.requestFocus(); root.requestApplyInsets()
        when(page) { "settings"->settings(); "zones"->zones(); "log"->journal(); "test"->test(); else->home() }
    }
    private fun toast(s: String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun open(i: Intent) { if(runCatching { startActivity(i) }.isFailure) toast("לא נמצא מסך מתאים במכשיר") }
    private fun appDetails()=open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,appUri))
    private fun notificationAccess()=open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    private fun notifPermission() {
        if (Build.VERSION.SDK_INT>=33 && !AndroidState.permitted(this,Manifest.permission.POST_NOTIFICATIONS)) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),10)
        else open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
    }
    private fun locationPermission() {
        if(!AndroidState.permitted(this,Manifest.permission.ACCESS_FINE_LOCATION)) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION),11)
        else open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    }
    private fun backgroundPermission() {
        if(!AndroidState.permitted(this,Manifest.permission.ACCESS_FINE_LOCATION)) { locationPermission(); return }
        if(Build.VERSION.SDK_INT==29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),12) else appDetails()
    }
    private fun batteryPermission()=open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    private fun channel(id: String)=open(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName).putExtra(Settings.EXTRA_CHANNEL_ID,id))
    private fun usageGuide() {
        AlertDialog.Builder(this).setTitle("הגדרה ראשונה").setMessage(
            "1. אפשר למסנן גישה להתראות. התקנת APK באנדרואיד 13 ומעלה עלולה לדרוש פתיחת פרטי האפליקציה > ⋮ > אפשר הגדרות מוגבלות, ורק אז הפעלת הגישה להתראות.\n\n"+
            "2. אפשר התראות, מיקום מדויק ומיקום כל הזמן. אפשר גם פעילות ללא הגבלת סוללה. בסמסונג בדוק שהמסנן לא ברשימת יישומים במצב שינה עמוקה.\n\n"+
            "3. בהגדרות בחר את יישום ידידים והזן מפתח מפות. בדוק שהצליל נשמע כשהמסך נעול. השאר את ההתראות של ידידים נשמעות עד שהתראה אמיתית הגיעה דרך המסנן.\n\n"+
            "4. התחל במצב ניסיון. רק אחרי שבדקת את היומן ואת הצליל, שקול להפעיל סינון שמסיר התראות מקוריות.")
            .setPositiveButton("למסך ההרשאות") { _,_ -> show("home") }.setNegativeButton("סגור",null).show()
    }
    private fun home() {
        val awake=AndroidState.listening(this) && YedidimListener.connected
        header("מסנן ידידים", if(!cfg.enabled) "מושהה · התראות המקור אינן משתנות" else if(cfg.trial) "מצב ניסיון · שום התראה לא נמחקת" else "סינון פעיל · רק כשיש ודאות")
        val crash=Guard.last(this)
        if(crash.isNotBlank()) {
            val report=card("דוח תקלה אחרונה")
            paragraph(report,"המסנן נתקל בתקלה. ההתראות ממשיכות לעבור. אפשר להעתיק את הדוח ולשלוח אותו.",6)
            paragraph(report,crash.take(600),3)
            add(report,button("העתק דוח תקלה") { copyText(crash) },7)
            add(report,button("מחק דוח") { Guard.clear(this); render() },5)
        }
        val watch=card("אבחון קריאה")
        paragraph(watch,"כמה התראות המסנן קיבל מהמכשיר, ומי שלח אותן. זה מה שמפריד בין האזנה שלא עובדת לבין התראה שמגיעה מיישום אחר.",6)
        val connectedAt=Watch.connectedAt(this)
        paragraph(watch,if(connectedAt>0) "המאזין התחבר לאחרונה: ${stamp(connectedAt)}" else "המאזין לא דיווח חיבור מאז ההתקנה.",3)
        paragraph(watch,"התקבלו ${Watch.total(this)} · מהיישום שנבחר ${Watch.matched(this)}",3)
        val recent=Watch.recent(this)
        if(recent.isEmpty()) paragraph(watch,"עוד לא התקבלה אף התראה.",3)
        recent.forEach { seen -> paragraph(watch,"${appLabel(seen.pkg)} · ${seen.count} · ${stamp(seen.at)}",2) }
        if(recent.isNotEmpty() && Watch.matched(this)==0) paragraph(watch,"אף התראה לא הגיעה מהיישום שנבחר. בדוק בהגדרות שהמקור הוא האפליקציה שמתריעה.",3)
        add(watch,button("אפס מונה אבחון") { Watch.clear(this); render() },7)
        val controls=card("הפעלה")
        toggle(controls,"המסנן פעיל",cfg.enabled,"כשהמסנן כבוי, הוא לא משנה התראות.") { v,on ->
            if(on && cfg.pkg.isBlank()) { v.isChecked=false; toast("בחר קודם את יישום ידידים בהגדרות"); show("settings") }
            else { cfg.enabled=on; if(on && AndroidState.listening(this)) runCatching { android.service.notification.NotificationListenerService.requestRebind(AndroidState.listener(this)) }; Health.check(this); show("home") }
        }
        toggle(controls,"מצב ניסיון",cfg.trial,"במצב ניסיון כל אירוע מועבר, עם הסבר מה היה קורה בסינון אמיתי.") { _,trial ->
            if(trial) { cfg.trial=true; show("home"); return@toggle }
            if(!awake || !AndroidState.location(this) || !AndroidState.background(this) || !AndroidState.battery(this) ||
                !Sounds.audible(this,cfg.eventChannel) || !Sounds.audible(this,Sounds.HEALTH) || !Sounds.phoneAudible(this) || cfg.pkg.isBlank() || cfg.key()==null) {
                toast("השלם את ההרשאות, הצליל, בחירת המקור ומפתח המפות לפני סינון אמיתי"); show("home"); return@toggle
            }
            AlertDialog.Builder(this).setTitle("להפעיל סינון אמיתי?").setMessage("אירוע שנמצא מחוץ לטווח יירשם ביומן וההתראה המקורית תוסר. אם משהו לא ברור או לא עובד, האירוע יועבר. מומלץ לבדוק תחילה התראה אמיתית כשהמסך נעול.")
                .setPositiveButton("הפעל סינון") { _,_ -> cfg.trial=false; show("home") }
                .setNegativeButton("השאר במצב ניסיון") { _,_ -> show("home") }.setOnCancelListener { show("home") }.show()
        }
        add(controls,button("אשף ההגדרה") { usageGuide() },15)
        val checks=card("בדיקת תקינות")
        fun check(name: String,desc: String,ok: Boolean,fix: String="פתיחת ההגדרה", action: ()->Unit) {
            add(checks,View(this).apply { setBackgroundColor(Color.rgb(234,233,231)) },14,dp(1))
            add(checks,text((if(ok) "תקין · " else "לטיפול · ")+name,17f,if(ok) TEAL else RED,true),12)
            paragraph(checks,desc,4); if(!ok) add(checks,button(fix,action=action),7)
        }
        check("גישה להתראות","רק יישום המקור שנבחר מעובד. בהרשאה המוגבלת, פתח את פרטי האפליקציה ובחר ⋮ > אפשר הגדרות מוגבלות.",AndroidState.listening(this),"אפשר גישה להתראות",::notificationAccess)
        if(Build.VERSION.SDK_INT>=33 && !AndroidState.listening(this)) add(checks,button("פרטי האפליקציה · הגדרות מוגבלות",action=::appDetails),6)
        check("חיבור שירות ההאזנה","המכשיר מעדכן את החיבור. המסנן מבקש חיבור מחדש אם הוא מתנתק.",awake,"נסה להתחבר מחדש") {
            if(AndroidState.listening(this)) { Health.check(this); toast("נשלחה בקשת חיבור"); root.postDelayed({ if(page=="home") render() },1200) } else notificationAccess()
        }
        check("שליחת התראות", "צריך לאפשר התראות כדי לשמוע אירועים ואזהרות.",AndroidState.notifications(this),"אפשר התראות",::notifPermission)
        check("צליל ורטט לאירועים", "כוון את עוצמת ההתראות במכשיר. מצב שקט או 'נא לא להפריע' עשוי להשתיק.",Sounds.audible(this,cfg.eventChannel),"הגדרות צליל לאירועים") { channel(cfg.eventChannel) }
        check("עוצמת צליל במכשיר", "בטל מצב שקט או נא לא להפריע והגבר את עוצמת ההתראות. המסנן אינו עוקף את הגדרות המכשיר.",Sounds.phoneAudible(this),"פתח הגדרות צליל") { open(Intent(Settings.ACTION_SOUND_SETTINGS)) }
        check("צליל ורטט לתקלות", "בלי צליל לתקלות אי אפשר לסמוך על התרעת התקינות.",Sounds.audible(this,Sounds.HEALTH),"הגדרות צליל לתקלות") { channel(Sounds.HEALTH) }
        check("מיקום מדויק", "המיקום משמש לחישוב נסיעה רק בעת הצורך.",AndroidState.location(this),"אפשר מיקום מדויק",::locationPermission)
        check("מיקום כל הזמן", "בפרטי האפליקציה, בחר הרשאות > מיקום > אפשר כל הזמן וסמן מיקום מדויק.",AndroidState.background(this),"אפשר מיקום כל הזמן",::backgroundPermission)
        check("החרגה מחיסכון בסוללה", "בסמסונג, בדוק גם שהמסנן אינו ביישומים במצב שינה עמוקה.",AndroidState.battery(this),"בטל הגבלת סוללה",::batteryPermission)
        check("יישום המקור", sourceLabel(),cfg.pkg.isNotBlank(),"בחר יישום") { show("settings") }
        check("מפתח מפות", "בלי מפתח תקין, לא יוסרו התראות בגלל כשל במפות. שמירת מפתח אינה בדיקת התחברות.",cfg.key()!=null,"הגדרת מפתח") { show("settings") }
        paragraph(checks,"בדיקות רקע עשויות להתעכב. אם המכשיר כבה, האפליקציה נעצרת בכפייה או התראות המסנן חסומות, הוא לא יכול להתריע.",15)
    }
    private fun stamp(ms: Long)=java.text.SimpleDateFormat("dd/MM HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date(ms))
    private fun appLabel(pkg: String)=runCatching { packageManager.getApplicationInfo(pkg,0).loadLabel(packageManager).toString() }.getOrDefault(pkg)
    private fun sourceLabel(): String=if(cfg.pkg.isBlank()) "לא נבחר יישום" else runCatching { packageManager.getApplicationInfo(cfg.pkg,0).loadLabel(packageManager).toString() }.getOrDefault(cfg.pkg)
    private fun chooseSource(result: TextView) {
        val base=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val choices=packageManager.queryIntentActivities(base,0).filter { it.activityInfo.packageName!=packageName }.distinctBy { it.activityInfo.packageName }
            .sortedWith(compareBy(java.text.Collator.getInstance(Locale.forLanguageTag("he-IL"))) { it.loadLabel(packageManager).toString() })
        val options=choices.map { "${it.loadLabel(packageManager)}\n${it.activityInfo.packageName}" }.toTypedArray()
        if(options.isEmpty()) { toast("לא נמצאו אפליקציות שניתנות לפתיחה"); return }
        AlertDialog.Builder(this).setTitle("בחר את אפליקציית ידידים").setItems(options) { _,which ->
            val info=choices[which]; val p=info.activityInfo.packageName
            if(cfg.pkg!=p) { cfg.pkg=p; cfg.trial=true; cfg.enabled=false }
            result.text=sourceLabel(); toast("המקור נבחר. לאחר שינוי מקור, צריך להפעיל מחדש במצב ניסיון.")
        }.setNegativeButton("ביטול",null).show()
    }
    private fun clock(minutes: Int)=String.format(java.util.Locale.ROOT,"%02d:%02d",minutes/60,minutes%60)
    private fun pickTime(current: Int,set: (Int)->Unit) {
        android.app.TimePickerDialog(this,{ _: android.widget.TimePicker,h: Int,m: Int -> set(h*60+m) },current/60,current%60,true).show()
    }
    private fun settings() {
        if(aliasesOpen) { venueAliases(); return }
        header("הגדרות", "בחר מקור, זמן נסיעה וצליל. המפתח נשמר רק במכשיר.")
        val base=card("כללי החלטה")
        val src=text(sourceLabel(),16f,TEAL,true); add(base,src,8); add(base,button("בחר אפליקציית מקור") { chooseSource(src) },7)
        val minutes=field(base,"זמן נסיעה מרבי בדקות",cfg.minutes.toString(),InputType.TYPE_CLASS_NUMBER)
        val words=field(base,"תמיד להעביר · מילה בכל שורה",cfg.words.joinToString("\n"),multi=true)
        add(base,button("שמור כללים",true) {
            val n=minutes.text.toString().toIntOrNull()
            if(n==null || n !in 1..120) { minutes.error="יש להזין 1 עד 120 דקות"; return@button }
            val terms=words.text.toString().split(Regex("[\n,;]+")).map(String::trim).filter(String::isNotEmpty).distinct()
            if(terms.size>100 || terms.any { it.length>60 }) { words.error="עד 100 ביטויים, 60 תווים לכל ביטוי"; return@button }
            cfg.minutes=n; cfg.words=terms; toast("הכללים נשמרו")
        },14)
        val quiet=card("שעות שקט")
        paragraph(quiet,"בשעות האלה עוברות רק מילות חירום. כל השאר נרשם ביומן. במצב סינון אמיתי ההתראה מוסרת; במצב ניסיון היא עדיין מוצגת, מסומנת \"היה מסונן\".")
        toggle(quiet,"פעיל",cfg.quietEnabled,"מומלץ להפעיל רק אחרי שבדקת את הסינון ביום.") { _,b -> cfg.quietEnabled=b; render() }
        add(quiet,button("משעה ${clock(cfg.quietStart)}") { pickTime(cfg.quietStart) { cfg.quietStart=it; render() } },7)
        add(quiet,button("עד ${clock(cfg.quietEnd)}") { pickTime(cfg.quietEnd) { cfg.quietEnd=it; render() } },5)
        paragraph(quiet,if(cfg.quietEnabled) "פעיל: ${clock(cfg.quietStart)} עד ${clock(cfg.quietEnd)}" else "כבוי. כל ההתראות נבדקות לפי הכללים הרגילים.",4)
        val black=card("רשימה שחורה")
        paragraph(black,"התראה שמכילה אחד מהמחרוזות האלה מסוננת תמיד, גם עם מספר בית, ובלי לפנות לגוגל. מילות חירום עוברות בכל מקרה. מחרוזת שנמצאת גם בלבנה עוברת.")
        val blackField=field(black,"מחרוזת בכל שורה",cfg.blackList.joinToString("\n"),multi=true)
        add(black,button("שמור רשימה שחורה") {
            val list=blackField.text.toString().split(Regex("[\n,;]+")).map(String::trim).filter(String::isNotEmpty).distinct()
            if(list.size>60 || list.any { it.length>60 }) { blackField.error="עד 60 מחרוזות, 60 תווים לכל אחת"; return@button }
            cfg.blackList=list; toast("הרשימה השחורה נשמרה")
        },7)
        val white=card("רשימה לבנה")
        paragraph(white,"התראה שמכילה אחד מהמחרוזות האלה עוברת תמיד, בלי לפנות לגוגל. אם אותה מחרוזת נמצאת גם בשחורה, הלבנה מנצחת. הרשימות נשמרות במכשיר בלבד.")
        val whiteField=field(white,"מחרוזת בכל שורה",cfg.whiteList.joinToString("\n"),multi=true)
        add(white,button("שמור רשימה לבנה") {
            val list=whiteField.text.toString().split(Regex("[\n,;]+")).map(String::trim).filter(String::isNotEmpty).distinct()
            if(list.size>60 || list.any { it.length>60 }) { whiteField.error="עד 60 מחרוזות, 60 תווים לכל אחת"; return@button }
            cfg.whiteList=list; toast("הרשימה הלבנה נשמרה")
        },7)
        val sound=card("צליל")
        paragraph(sound,"הצליל והרטט תלויים גם בעוצמת ההתראות ובהגדרות הערוץ של Android.")
        add(sound,button("בחר צליל") {
            @Suppress("DEPRECATION") startActivityForResult(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"צליל לאירועי ידידים")
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,cfg.sound ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)),61)
        },10)
        add(sound,button("נגן דוגמת צליל") {
            if(!AndroidState.notifications(this)) { notifPermission(); return@button }
            val n=android.app.Notification.Builder(this,cfg.eventChannel).setSmallIcon(R.drawable.ic_alert).setContentTitle("צליל ניסיון במסנן ידידים")
                .setContentText("זו בדיקת צליל בלבד, לא התקבל אירוע").setContentIntent(Sounds.main(this)).setAutoCancel(true).build()
            getSystemService(NotificationManager::class.java).notify(908,n)
        },7)
        add(sound,button("הגדרות ערוץ ההתראות") { channel(cfg.eventChannel) },7)
        val api=card("מפתח Google Maps")
        paragraph(api,if(cfg.key()!=null) "יש מפתח שמור. השדה ריק כדי לא להציג אותו." else "אין מפתח שמור.")
        val key=field(api,"הזן מפתח חדש",type=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,forceLtr=true)
        add(api,button("שמור מפתח",true) {
            val k=key.text.toString().trim()
            if(!Regex("[A-Za-z0-9_-]{15,180}").matches(k)) { key.error="יש להדביק מפתח API תקין"; return@button }
            runCatching { cfg.saveKey(k) }.onSuccess { key.text.clear(); toast("המפתח נשמר במכשיר"); render() }.onFailure { toast("לא ניתן היה לשמור את המפתח") }
        },12)
        add(api,button("הסר את המפתח") {
            AlertDialog.Builder(this).setTitle("להסיר את מפתח המפות?").setMessage("אירועים שתלויים במפות יועברו בהיעדר מפתח. שום מידע לא יימחק מהיומן.")
                .setPositiveButton("הסר") { _,_ -> runCatching { cfg.saveKey(""); cfg.trial=true }.onFailure { toast("המפתח לא הוסר") }; render() }
                .setNegativeButton("ביטול",null).show()
        },7)
        paragraph(api,"למפתח המוגבל לאפליקציה, שם החבילה הוא $packageName. טביעת החתימה מופיעה בהוראות ההתקנה. המגבלה המקומית: עד 100 קריאות ביום לכל שירות, בנוסף למכסות שתגדיר ב-Google Cloud.")
        add(api,button("פרטיות ותנאים") {
            AlertDialog.Builder(this).setTitle("פרטיות ותנאי שימוש").setMessage(
                "מסנן אישי, ללא חשבון, פרסום או איסוף נתונים על ידי המפתח. Android נותן גישה להתראות; המסנן מעבד רק את האפליקציה שבחרת. היומן נשמר במכשיר עד 30 ימים. " +
                "כתובת ומיקומים נשלחים ל-Google Maps לפי הצורך. כשעורכים אזור עם מפת הרחובות נשלחים גם מרכז המפה, גודל התצוגה ורמת ההגדלה. לחיצה על ניווט פותחת את הכתובת ב-Waze. שירותים אלה פועלים לפי התנאים ומדיניות הפרטיות שלהם. " +
                "המסנן אינו תחליף לערוץ חירום או להתראות המקור. זמני נסיעה הם אומדן. אין להשתמש באפליקציה בזמן נהיגה.")
                .setPositiveButton("פרטיות Google") { _,_ -> open(Intent(Intent.ACTION_VIEW,Uri.parse("https://policies.google.com/privacy"))) }
                .setNeutralButton("תנאי Google Maps") { _,_ -> open(Intent(Intent.ACTION_VIEW,Uri.parse("https://maps.google.com/help/terms_maps/"))) }
                .setNegativeButton("סגור",null).show()
        },9)
        add(api,button("עזרה בהגדרת מפתח") { open(Intent(Intent.ACTION_VIEW,Uri.parse("https://developers.google.com/maps/api-security-best-practices"))) },9)
        val street=card("רקע רחובות")
        paragraph(street,if(cfg.viewKey()!=null) "מפתח מפה נפרד שמור במכשיר." else "כדי לצייר אזור על מפת רחובות, יש להזין מפתח נפרד ל-Maps Static API.")
        paragraph(street,"המפתח הזה אינו מחליף את המפתח לחיפוש כתובות ולזמן נסיעה. האפליקציה טוענת מפה רק כשעורכים אזור, ועד 30 בקשות ביום. הגדר גם מכסה בצד של Google.")
        val backgroundKey=field(street,"מפתח רקע הרחובות",type=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,forceLtr=true)
        add(street,button("שמור מפתח לרקע הרחובות",true) {
            val value=backgroundKey.text.toString().trim()
            if(!Regex("[A-Za-z0-9_-]{15,180}").matches(value)) { backgroundKey.error="יש להזין מפתח API תקין"; return@button }
            if(value==cfg.key()) { backgroundKey.error="יש להשתמש במפתח נפרד ל-Maps Static API"; return@button }
            runCatching { cfg.saveViewKey(value) }.onSuccess {
                backgroundKey.text.clear(); toast("מפתח רקע הרחובות נשמר. אפשר לצייר אזור."); show("zones")
            }.onFailure { toast("מפתח המפה לא נשמר") }
        },9)
        if(cfg.viewKey()!=null) add(street,button("הסר את מפתח רקע הרחובות") {
            AlertDialog.Builder(this).setTitle("להסיר את מפתח המפה?").setMessage("האזורים והשירותים האחרים נשארים. לא יוצג רקע רחובות עד להזנת מפתח חדש.")
                .setPositiveButton("הסר") { _,_ -> runCatching { cfg.saveViewKey("") }.onSuccess { toast("מפתח המפה הוסר") }.onFailure { toast("המפתח לא הוסר") }; render() }
                .setNegativeButton("ביטול",null).show()
        },7)
        add(street,button("עזרה בהגדרת מפות רחובות") { open(Intent(Intent.ACTION_VIEW,Uri.parse("https://developers.google.com/maps/documentation/maps-static/usage-and-billing"))) },7)
        if(openStreetSection) { openStreetSection=false; panelScroll.post { if(page=="settings") panelScroll.scrollTo(0,street.top) } }

    }
    private fun venueAliases() {
        header("שמות מקומות", "כאשר אין כתובת מלאה בהתראה, אפשר לנסות כתובת שאישרת למקום באותו יישוב. היא עדיין נבדקת מול Google.")
        val controls=card()
        add(controls,button("הוסף מקום",true) { editVenueAlias(null) },4)
        add(controls,button("הדבק הצעות לבדיקה") { pasteVenueAliases() },6)
        add(controls,button("חזרה להגדרות") { aliasesOpen=false; render() },3)
        val items=cfg.venueAliases
        if(items.isEmpty()) paragraph(controls,"עדיין אין שמות שמורים.",5)
        items.sortedBy { it.name }.forEach { entry ->
            val pane=card(entry.name)
            paragraph(pane,entry.address.display)
            add(pane,button("ערוך") { editVenueAlias(entry) },7)
            add(pane,button("הסר") {
                AlertDialog.Builder(this).setTitle("להסיר את שם המקום?").setMessage(entry.name)
                    .setNegativeButton("ביטול",null).setPositiveButton("הסר") { _,_ ->
                        cfg.venueAliases=cfg.venueAliases.filterNot { it.key==entry.key }; render()
                    }.show()
            },4)
        }
    }
    private fun editVenueAlias(existing: VenueAlias?) {
        val form=col().apply { setPadding(dp(20),dp(8),dp(20),dp(8)); layoutDirection=View.LAYOUT_DIRECTION_RTL }
        val name=field(form,"שם המקום כפי שמופיע בהתראה",existing?.name.orEmpty())
        val city=field(form,"יישוב",existing?.address?.city.orEmpty())
        val street=field(form,"רחוב ומספר בית",existing?.streetLine.orEmpty())
        paragraph(form,"אשר רק כתובת מלאה שבדקת. אם יש למקום כמה סניפים או כניסות, שמור רק שם שמזהה את המקום המדויק.",5)
        val scroller=ScrollView(this).apply { addView(form) }
        val dialog=AlertDialog.Builder(this).setTitle(if(existing==null) "הוסף שם מקום" else "ערוך שם מקום")
            .setView(scroller).setNegativeButton("ביטול",null).setPositiveButton("אשר ושמור",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entry=VenueAlias.create(name.text.toString(),city.text.toString(),street.text.toString())
                if(entry==null) { street.error="יש להזין שם, יישוב ורחוב עם מספר בית"; return@setOnClickListener }
                val prior=cfg.venueAliases.filterNot { it.key==existing?.key }
                if(prior.any { it.key==entry.key }) { name.error="כבר יש שם כזה ביישוב הזה"; return@setOnClickListener }
                if(prior.size>=VenueAlias.LIMIT) { name.error="אפשר לשמור עד ${VenueAlias.LIMIT} שמות"; return@setOnClickListener }
                cfg.venueAliases=prior+entry; dialog.dismiss(); render()
            }
        }; dialog.show()
    }
    private fun pasteVenueAliases() {
        val form=col().apply { setPadding(dp(20),dp(8),dp(20),dp(8)); layoutDirection=View.LAYOUT_DIRECTION_RTL }
        paragraph(form,"שורה לכל הצעה: שם מקום | יישוב | רחוב ומספר בית. שום הצעה לא תישמר לפני אישור.")
        val pasted=field(form,"הצעות",multi=true)
        val dialog=AlertDialog.Builder(this).setTitle("הדבק הצעות").setView(form)
            .setNegativeButton("ביטול",null).setPositiveButton("הצג לבדיקה",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val proposals=VenueAlias.parseImport(pasted.text.toString())
                if(proposals==null) { pasted.error="יש לבדוק את המבנה, את מספרי הבתים ושאין כפילויות"; return@setOnClickListener }
                val prior=cfg.venueAliases
                if(prior.size+proposals.size>VenueAlias.LIMIT || proposals.any { item -> prior.any { it.key==item.key } }) {
                    pasted.error="הרשימה מלאה או שיש שם שכבר שמור. ערוך אותו מהרשימה במקום להחליף אותו."; return@setOnClickListener
                }
                val summary=proposals.joinToString("\n\n") { "${it.name}\n${it.address.display}" }
                AlertDialog.Builder(this).setTitle("לאשר את הכתובות האלו?").setMessage(summary)
                    .setNegativeButton("חזור לעריכה",null).setPositiveButton("אשר ושמור") { _,_ ->
                        cfg.venueAliases=prior+proposals; dialog.dismiss(); render()
                    }.show()
            }
        }; dialog.show()
    }
    private fun zones() {
        val z=cfg.zones
        val editing=zoneEdit
        if(editing==null) {
            header("אזורים", "אירוע בתוך אזור שסימנת יועבר בלי בדיקת זמן נסיעה.")
            val box=card("האזורים שלי")
            if(z.isEmpty()) paragraph(box,"עדיין לא שמורים אזורים.")
            z.forEachIndexed { i,zone ->
                smallHeading(box,zone.name); paragraph(box,"${zone.vertices.size} נקודות")
                add(box,button("עריכה · ${zone.name}") { zoneEdit=i; render() },6)
                add(box,button("מחיקה · ${zone.name}") {
                    AlertDialog.Builder(this).setTitle("למחוק את ${zone.name}?").setMessage("זמן הנסיעה ייבדק לאירועים באזור, אם אין אזור אחר שמכסה אותם.")
                        .setPositiveButton("מחק") { _,_ -> cfg.putZoneDraft(zone,null); cfg.zones=cfg.zones.filterIndexed { n,_ -> n!=i }; render() }.setNegativeButton("ביטול",null).show()
                },5)
            }
            add(box,button(if(cfg.zoneDraft(null)!=null) "המשך טיוטת אזור חדש" else "צייר אזור חדש",true) { zoneEdit=-1; render() },12)
            return
        }
        val zone=z.getOrNull(editing)
        val draft=cfg.zoneDraft(zone)
        header(if(zone==null) "אזור חדש" else "עריכת אזור", "הקש לפי הסדר על שלוש פינות או יותר. גרור פינה כדי להזיז אותה.")
        val box=card()
        val hasStreetKey=cfg.viewKey()!=null
        val pictureStatus=text(if(hasStreetKey) MapStatus.LOADING.text else MapStatus.NEED_KEY.text,15f,SECONDARY)
        add(box,pictureStatus,8)
        val map=ZoneMapView(this,z.filterIndexed { idx,_ -> idx!=editing },draft?.points ?: zone?.vertices.orEmpty(),StaticGoogleLayer(this,cfg),hasStreetKey)
        map.restoreCamera(draft?.camera)
        if(!hasStreetKey) add(box,button("הגדר רקע רחובות",true) { openStreetSection=true; show("settings") },7)
        val refresh=button("טען את המפה מחדש") { map.retry() }.apply { visibility=View.GONE }
        var mapStatus=if(hasStreetKey) MapStatus.LOADING else MapStatus.NEED_KEY
        var syncNavigation: ()->Unit={}
        map.onStatus={ state -> mapStatus=state; syncNavigation() }
        add(box,map,10,dp(if(hasStreetKey) 340 else 175))
        add(box,refresh,7)
        val summary=text("${map.points.size} נקודות",14f,TEAL,true)
        add(box,summary,7)
        val actions=LinearLayout(this).apply { layoutDirection=View.LAYOUT_DIRECTION_RTL }
        fun mapButton(s: String, act:()->Unit): Button = button(s,action=act).also {
            actions.addView(it,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(4) }) }
        val closer=mapButton("התקרב") { map.zoom(1) }
        val farther=mapButton("התרחק") { map.zoom(-1) }
        val undo=mapButton("בטל נקודה") { map.undo() }
        add(box,actions,8)
        val moveButton=button("הזז מפה") {
            if(map.navigationPending()) map.applyNavigation() else map.beginNavigation()
            syncNavigation()
        }
        val cancelMove=button("בטל הזזה") { map.cancelNavigation(); syncNavigation() }
        if(hasStreetKey) { add(box,moveButton,7); add(box,cancelMove,6) }
        syncNavigation={
            val moving=map.navigationPending()
            pictureStatus.text=if(moving) "גרור או התקרב, ואז לחץ על ״טען תצוגה חדשה״. זו תצוגה מקדימה. רחובות מחוץ לתמונה יופיעו לאחר הטעינה." else mapStatus.text
            moveButton.text=if(moving) "טען תצוגה חדשה" else "הזז מפה"
            moveButton.isEnabled=mapStatus!=MapStatus.LOADING
            cancelMove.visibility=if(moving) View.VISIBLE else View.GONE
            refresh.visibility=if(hasStreetKey && !moving && mapStatus !in listOf(MapStatus.READY,MapStatus.LOADING,MapStatus.LOCAL_QUOTA,MapStatus.PROVIDER_QUOTA)) View.VISIBLE else View.GONE
            closer.visibility=if(moving || !hasStreetKey) View.VISIBLE else View.GONE
            farther.visibility=closer.visibility
            undo.visibility=if(moving) View.GONE else View.VISIBLE
        }
        syncNavigation()
        add(box,button("נקה נקודות") { map.clear() },6)
        add(box,button("מצא כתובת על המפה") {
            if(!hasStreetKey) { openStreetSection=true; show("settings"); return@button }
            if(cfg.key()==null) { toast("לחיפוש כתובות דרוש המפתח הרגיל ל-Geocoding API"); return@button }
            val form=col().apply { setPadding(dp(20),0,dp(20),dp(8)) }
            val address=field(form,"רחוב ומספר")
            val city=field(form,"יישוב")
            val dialog=AlertDialog.Builder(this).setTitle("מצא כתובת על המפה").setView(form).setPositiveButton("חפש",null).setNegativeButton("ביטול",null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val parts=AddressParser.parse("${address.text.toString().trim()}, ${city.text.toString().trim()}, ישראל")
                    if(parts.isEmpty()) { address.error="הזן רחוב, מספר ויישוב"; return@setOnClickListener }
                    dialog.dismiss(); val n=generation; pictureStatus.text="מחפש כתובת…"
                    AndroidState.io.execute {
                        val found=runCatching { GoogleMaps(this,cfg).locate(parts,Deadline({SystemClock.elapsedRealtime()},10_000)) }
                        runOnUiThread {
                            if(n!=generation) return@runOnUiThread
                            val place=found.getOrNull()
                            if(place==null) pictureStatus.text=(found.exceptionOrNull() as? GeoFailure)?.why?.label ?: "לא נמצאה כתובת מדויקת"
                            else map.center(place.second)
                        }
                    }
                }
            }; dialog.show()
        },6)
        add(box,button("מרכז במיקום שלי") {
            if(!AndroidState.location(this)) { locationPermission(); return@button }
            val n=generation
            AndroidState.io.execute {
                val fix=runCatching { AndroidState.origin(this,Deadline({SystemClock.elapsedRealtime()},5_000)) }.getOrNull()
                runOnUiThread { if(n==generation) { if(fix!=null) map.center(fix.point) else toast("אין מיקום מדויק כרגע") } }
            }
        },6)
        add(box,button("הוסף פינה לפי קואורדינטות") {
            val form=col().apply { setPadding(dp(20),0,dp(20),dp(8)) }
            val lat=field(form,"קו רוחב",forceLtr=true)
            val lon=field(form,"קו אורך",forceLtr=true)
            val dialog=AlertDialog.Builder(this).setTitle("הוספת פינה").setView(form).setPositiveButton("הוסף",null).setNegativeButton("ביטול",null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val x=lat.text.toString().trim().toDoubleOrNull(); val y=lon.text.toString().trim().toDoubleOrNull()
                    if(x==null || y==null || x !in 29.35..33.45 || y !in 34.05..36.05) { lat.error="הזן קואורדינטות עשרוניות באזור ישראל"; return@setOnClickListener }
                    map.addPoint(Point(x,y)); dialog.dismiss()
                }
            }; dialog.show()
        },6)

        if(!hasStreetKey) add(box,button("הצג רשת קואורדינטות ללא רחובות") {
            map.layoutParams=map.layoutParams.apply { height=dp(340) }
            map.useGrid(); pictureStatus.text="מצב ידני: רשת קואורדינטות ללא רקע רחובות."
        },6)
        paragraph(box,"סמן וערוך פינות בלי לטעון תמונה חדשה. כדי לשנות תצוגה, לחץ ״הזז מפה״. טיוטת הנקודות נשמרת במכשיר, ללא תמונת המפה.",8)
        paragraph(box,"המפה שולחת ל-Google את מרכז התצוגה וההגדלה, והחיפוש שולח את הכתובת שהזנת. פינות האזור נשמרות במכשיר.",7)
        val name=field(box,"שם האזור",draft?.name ?: zone?.name.orEmpty())
        fun persistDraft() {
            val vertices=map.points.toList()
            val title=name.text.toString()
            if(title!=zone?.name.orEmpty() || vertices!=zone?.vertices.orEmpty()) cfg.putZoneDraft(zone,ZoneDraft(title,vertices,map.camera()))
            else if(cfg.zoneDraft(zone)!=null) cfg.putZoneDraft(zone,null)
        }
        map.changed={ summary.text="${map.points.size} נקודות" }
        map.settled={ persistDraft() }
        name.addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) {}
            override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) {}
            override fun afterTextChanged(s: Editable?) { persistDraft() }
        })
        add(box,button("שמור אזור",true) {
            if(name.text.toString().trim().length !in 1..50) { name.error="יש להזין שם של 1 עד 50 תווים"; return@button }
            if(!Geometry.valid(map.points)) { toast("סמן לפחות שלוש פינות שונות, בלי שקווים יחצו זה את זה"); return@button }
            val newZone=Zone(name.text.toString().trim(),map.points.toList())
            cfg.zones=z.toMutableList().apply { if(editing>=0) set(editing,newZone) else add(newZone) }
            cfg.putZoneDraft(zone,null); zoneEdit=null; render()
        },13)
        add(box,button("מחק טיוטה") {
            AlertDialog.Builder(this).setTitle("למחוק את הטיוטה?").setMessage("האזורים השמורים לא ישתנו.")
                .setPositiveButton("מחק") { _,_ -> cfg.putZoneDraft(zone,null); zoneEdit=null; render() }
                .setNegativeButton("ביטול",null).show()
        },6)
        add(box,button("חזרה לאזורים") { zoneEdit=null; render() },6)
    }
    private fun journal() {
        header("יומן", "אירועים מ-30 הימים האחרונים. היומן נשמר במכשיר.")
        val box=card()
        add(box,button("ייצא עותק JSON") {
            @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE,"yedidim-journal.json"),62)
        })
        val n=generation
        val loading=text("טוען…",15f,SECONDARY); add(box,loading,10)
        AndroidState.io.execute {
            val rows=runCatching { Log(this).use { it.prune(); it.rows(journalPage) } }
            runOnUiThread {
                if(n!=generation || isFinishing) return@runOnUiThread
                box.removeView(loading)
                if(rows.isFailure) { paragraph(box,"לא ניתן היה לפתוח את היומן."); return@runOnUiThread }
                val items=rows.getOrThrow()
                if(items.isEmpty()) paragraph(box,"אין אירועים בדף הזה.")
                if(journalPage>0) add(box,button("דף חדש יותר") { journalPage--; render() },8)
                if(items.size==40) add(box,button("דף ישן יותר") { journalPage++; render() },7)
                val fmt=DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm",Locale.forLanguageTag("he-IL")).withZone(ZoneId.systemDefault())
                items.forEach { e ->
                    val row=card(e.title.ifBlank { "אירוע ללא כותרת" })
                    paragraph(row,fmt.format(Instant.ofEpochMilli(e.time)),4)
                    add(row,text(e.decision,16f,TEAL,true),8); paragraph(row,e.reason,3)
                    if(!e.address.isNullOrBlank()) paragraph(row,"כתובת: ${e.address}")
                    if(e.p!=null) paragraph(row,"מיקום מזוהה · Google Maps: ${e.p.lat}, ${e.p.lon}",3)
                    smallHeading(row,"טקסט מקורי"); paragraph(row,e.text.ifBlank { "ללא טקסט" },3)
                    if(e.mistaken) paragraph(row,"סומן כטעות",9) else add(row,button("זו הייתה טעות") {
                        AndroidState.io.execute { runCatching { Log(this).use { it.mistake(e.id) } }; runOnUiThread { if(page=="log") render() } }
                    },9)
                }
            }
        }
    }
    private fun test() {
        header("בדיקה", "הרץ את המסנן בלי להפעיל צליל או לשנות התראה אמיתית.")
        val box=card("הדבק התראה")
        val title=field(box,"סוג אירוע (כותרת)")
        val body=field(box,"הטקסט המלא",multi=true)
        paragraph(box,"כתובת לבדיקה: רחוב ומספר, עיר, ישראל. כתוב את הכתובת עם שני פסיקים ובשורה אחת.",7)
        val output=text("",16f,INK)
        var safeDiagnostic=""
        val copyDiagnostic=button("העתק אבחון בלבד") {
            val clipboard=getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("אבחון מסנן ידידים",safeDiagnostic))
            toast("הועתק אבחון ללא כתובת או מיקום")
        }.apply { visibility=View.GONE }
        val go=button("בדוק",true) {
            val a=Alert(title.text.toString(),body.text.toString()); if(a.title.isBlank() && a.text.isBlank()) { body.error="יש להזין טקסט או כותרת"; return@button }
            if(a.title.length+a.text.length>24_000) { body.error="הטקסט ארוך מדי"; return@button }
            val token=generation; val done=AtomicBoolean(false); val stamp=SystemClock.elapsedRealtime(); val trial=cfg.trial
            fun display(d: Decision,geocode: GeocodeDiagnostic?=null) {
                if(!done.compareAndSet(false,true) || token!=generation || isFinishing) return
                val decision=if(d.forward) "היה מועבר" else "היה מסונן"
                val behavior=if(trial) "\nמצב ניסיון: ההתראה הייתה מועברת בכל מקרה." else ""
                val diagnostic=when(d.why) {
                    Why.ADDRESS -> "לא נשלחה בקשה לגוגל. בדוק את מבנה הכתובת."
                    Why.VENUE_CONFLICT -> "לא נשלחה בקשה לגוגל. בדוק את הכתובת ששמרת לשם המקום."
                    Why.PLACE -> geocode?.let { "${it.label} אבחון: ${it.code}. זמן הנסיעה לא נבדק." }
                    Why.ROUTE -> "לא התקבל זמן נסיעה מאומת עם תנועה."
                    else -> null
                }
                output.text=listOfNotNull(d.forwardSourceLine(trial),"$decision: ${d.reason}",diagnostic,d.address,d.seconds?.let { "זמן נסיעה · Google Maps: ${formatMinutes(it)} דקות" }).joinToString("\n")+behavior
                safeDiagnostic=listOfNotNull(d.why.label,diagnostic,
                    if(d.why!=Why.PLACE) geocode?.label else null).joinToString("\n")
                copyDiagnostic.visibility=View.VISIBLE
                livePage=false
            }
            if(livePage) return@button
            safeDiagnostic=""; copyDiagnostic.visibility=View.GONE
            livePage=true; output.text="בודק…"
            val ui=android.os.Handler(mainLooper)
            val task=AndroidState.io.submit {
                var geocode: GeocodeDiagnostic?=null
                val report: (GeocodeDiagnostic)->Unit={ geocode=it }
                val testFilter=testFilterOverride?.invoke(report) ?: makeFilter(this,cfg,report)
                val d=testFilter.decide(a,cfg.words,cfg.zones,cfg.minutes,Deadline({SystemClock.elapsedRealtime()},15_000-(SystemClock.elapsedRealtime()-stamp)),quiet=cfg.quietNow(),white=cfg.whiteList,black=cfg.blackList)
                runOnUiThread { display(d,geocode) }
            }
            ui.postDelayed({ if(!done.get()) { task.cancel(true); display(Decision(Why.TIME)) } },15_000)
        }
        add(box,go,13); add(box,output,10); add(box,copyDiagnostic,8)
    }
    @Suppress("DEPRECATION") override fun onActivityResult(request: Int,result: Int,data: Intent?) {
        super.onActivityResult(request,result,data)
        if(result!=RESULT_OK) return
        when(request) {
            61 -> {
                val uri=if(Build.VERSION.SDK_INT>=33) data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI,Uri::class.java)
                    else data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                if(uri!=null) { cfg.sound=uri; Sounds.channels(this); toast("הצליל נשמר") }
            }
            62 -> data?.data?.let { uri -> AndroidState.io.execute {
                val ok=runCatching { checkNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter(Charsets.UTF_8).use { w -> Log(this).use { it.export(w) } } }.isSuccess
                runOnUiThread { toast(if(ok) "היומן יוצא למיקום שבחרת" else "ייצוא היומן נכשל") }
            } }
        }
    }
    @Suppress("DEPRECATION") override fun onBackPressed() {
        if(page=="settings" && aliasesOpen) { aliasesOpen=false; render(); return }
        if(page=="zones" && zoneEdit!=null) { zoneEdit=null; render() } else if(page!="home") show("home") else super.onBackPressed()
    }
}
