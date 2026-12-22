package il.yedidimfilter.app

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.*

internal class OfflineMap(ctx: Context,private val prior: List<Zone>,initial: List<Point>): View(ctx) {
    val points=initial.toMutableList()
    var changed: ()->Unit={}
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop=ViewConfiguration.get(ctx).scaledTouchSlop
    private var lat=initial.map { it.lat }.average().takeIf { it.isFinite() } ?: (29.35+33.45)/2
    private var lon=initial.map { it.lon }.average().takeIf { it.isFinite() } ?: (34.05+36.05)/2
    private var scale=9000.0*d
    private var initialized=false
    private var downX=0f; private var downY=0f; private var lastX=0f; private var lastY=0f
    private var moved=false; private var pinch=false; private var index=-1
    private val stretch=0.85
    private val detector=ScaleGestureDetector(ctx,object: ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { pinch=true; index=-1; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean { zoomAt(detector.scaleFactor,detector.focusX,detector.focusY); return true }
    })
    init {
        contentDescription="מפה לסימון אזור. הקש כדי להוסיף פינה, או גרור פינה לעריכה."
        isClickable=true; isFocusable=true
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(!initialized && w>0 && h>0 && points.size>=3) {
            val lx=(points.maxOf {it.lon}-points.minOf {it.lon})*stretch
            val ly=points.maxOf {it.lat}-points.minOf {it.lat}
            scale=min(w*0.70/max(lx,0.0003),h*0.70/max(ly,0.0003)).coerceIn(d*150.0,d*590_000.0)
        }
        if(w>0 && h>0) initialized=true
    }
    private fun x(l: Double)=(width/2.0+(l-lon)*scale*stretch).toFloat()
    private fun y(l: Double)=(height/2.0-(l-lat)*scale).toFloat()
    private fun toPoint(x: Float,y: Float)=Point(lat-(y-height/2.0)/scale,lon+(x-width/2.0)/(scale*stretch))
    private fun move(toLat: Double,toLon: Double) { lat=toLat.coerceIn(29.35,33.45); lon=toLon.coerceIn(34.05,36.05) }
    private fun zoomAt(factor: Float,atX: Float,atY: Float) {
        val before=toPoint(atX,atY); scale=(scale*factor).coerceIn(170.0*d,590_000.0*d)
        val after=toPoint(atX,atY); move(lat+before.lat-after.lat,lon+before.lon-after.lon); invalidate()
    }
    fun zoom(factor: Float)=zoomAt(factor,width/2f,height/2f)
    fun center(p: Point) { move(p.lat,p.lon); scale=max(scale,9000.0*d); invalidate() }
    fun addPoint(p: Point) { if (points.size<100 && p.valid) { points+=p; center(p); changed(); invalidate() } }
    fun undo() { if(points.isNotEmpty()) points.removeAt(points.lastIndex); changed(); invalidate() }
    fun clear() { points.clear(); changed(); invalidate() }
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(235,237,222))
        paint.strokeWidth=d; paint.color=Color.rgb(213,222,206); paint.style=Paint.Style.STROKE
        val hi=toPoint(width.toFloat(),0f); val lo=toPoint(0f,height.toFloat()); val step=when { scale<700*d->0.5;scale<4000*d->0.1;scale<30_000*d->0.02;else->0.005 }
        var grid=floor(lo.lon/step)*step
        while(grid<=hi.lon) { canvas.drawLine(x(grid),0f,x(grid),height.toFloat(),paint);grid+=step }
        grid=floor(lo.lat/step)*step
        while(grid<=hi.lat) { canvas.drawLine(0f,y(grid),width.toFloat(),y(grid),paint);grid+=step }
        paint.style=Paint.Style.FILL; paint.textSize=10*d; paint.color=Color.rgb(72,97,84)
        grid=ceil(lo.lon/step)*step
        while(grid<=hi.lon) { canvas.drawText(String.format(java.util.Locale.US,"%.3f°",grid),x(grid)+2*d,13*d,paint); grid+=step }
        grid=ceil(lo.lat/step)*step
        while(grid<=hi.lat) { canvas.drawText(String.format(java.util.Locale.US,"%.3f°",grid),4*d,y(grid)-2*d,paint); grid+=step }
        paint.style=Paint.Style.STROKE; paint.color=Color.rgb(107,141,124); paint.strokeWidth=1.2f*d
        canvas.drawCircle(width/2f,height/2f,6*d,paint)
        canvas.drawLine(width/2f-12*d,height/2f,width/2f+12*d,height/2f,paint)
        canvas.drawLine(width/2f,height/2f-12*d,width/2f,height/2f+12*d,paint)
        prior.forEach { polygon(canvas,it.vertices,false) }; polygon(canvas,points,true)
        val barMeters=if(scale>26_000*d) 100 else if(scale>3100*d) 1000 else 10_000
        val bar=(barMeters/111_195.0*scale).toFloat()
        paint.style=Paint.Style.FILL; paint.color=Color.rgb(251,249,241); canvas.drawRoundRect(6*d,height-30*d,max(bar+15*d,70*d),height-5*d,4*d,4*d,paint)
        paint.color=Color.rgb(39,63,49); canvas.drawRect(10*d,height-12*d,10*d+bar,height-10*d,paint)
        paint.textSize=11*d; canvas.drawText(if(barMeters==100) "100 מ׳" else "${barMeters/1000} ק״מ",10*d,height-15*d,paint)
    }
    private fun polygon(canvas: Canvas,pts: List<Point>,current: Boolean) {
        if(pts.isEmpty()) return
        val path=Path(); pts.forEachIndexed { i,p -> if(i==0) path.moveTo(x(p.lon),y(p.lat)) else path.lineTo(x(p.lon),y(p.lat)) }
        if(pts.size>=3) {
            path.close(); paint.style=Paint.Style.FILL; paint.color=if(current) 0x55006A58 else 0x33326C92
            canvas.drawPath(path,paint)
        }
        paint.style=Paint.Style.STROKE; paint.strokeWidth=d*if(current) 2.4f else 1.5f
        paint.color=if(current) Color.rgb(0,93,70) else Color.rgb(40,92,137); canvas.drawPath(path,paint)
        if(current) pts.forEach { p ->
            val xx=x(p.lon); val yy=y(p.lat)
            paint.style=Paint.Style.FILL; paint.color=Color.WHITE; canvas.drawCircle(xx,yy,d*7,paint)
            paint.color=Color.rgb(0,93,70); canvas.drawCircle(xx,yy,d*4.5f,paint)
        }
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true); moved=false; pinch=false; downX=event.x; downY=event.y;lastX=downX;lastY=downY
                index=points.indices.minByOrNull { i -> hypot(x(points[i].lon)-downX,y(points[i].lat)-downY) }
                    ?.takeIf { i -> hypot(x(points[i].lon)-downX,y(points[i].lat)-downY)<16*d } ?: -1
            }
            MotionEvent.ACTION_POINTER_DOWN -> { pinch=true; index=-1 }
            MotionEvent.ACTION_MOVE -> if(!pinch && !detector.isInProgress && event.pointerCount==1) {
                if(hypot(event.x-downX,event.y-downY)>slop) moved=true
                if(moved) {
                    if(index>=0) { points[index]=toPoint(event.x,event.y); changed() }
                    else move(lat+(event.y-lastY)/scale,lon-(event.x-lastX)/(scale*stretch))
                    lastX=event.x;lastY=event.y;invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if(!pinch && !moved && index<0 && points.size<100) { points+=toPoint(event.x,event.y); changed();invalidate();performClick() }
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
}
