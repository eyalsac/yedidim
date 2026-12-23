package il.yedidimfilter.app

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import java.util.concurrent.Future
import kotlin.math.*

/** A Google raster and its exact viewport travel together; points are never placed on a pending viewport. */
internal class ZoneMapView(ctx: Context,private val prior: List<Zone>,initial: List<Point>,
    private val layer: StreetLayer, private val enabled: Boolean): View(ctx) {
    val points=initial.toMutableList()
    var changed: ()->Unit={}
    var settled: ()->Unit={}
    var onStatus: (MapStatus)->Unit={}
    private val dp=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clickSlop=ViewConfiguration.get(ctx).scaledTouchSlop
    private var desired: MapFrame?=null
    private var shown: MapFrame?=null
    private var pixels: Bitmap?=null
    private var loaded=false
    private var dirty=false
    private var serial=0
    private var pending: Future<*>?=null
    private var manual=false
    private var navigating=false
    private var failedCamera: MapFrame?=null
    private var initialCamera: MapCamera?=null
    fun camera(): MapCamera?=(shown ?: desired)?.let { MapCamera(it.center,it.zoom) }
    fun restoreCamera(camera: MapCamera?) { initialCamera=camera }
    fun navigationPending(): Boolean=navigating
    fun beginNavigation() { if(!dirty && enabled && !manual && desired!=null) {
        val f=shown ?: desired!!
        desired=MapFrame.frame(f.center,f.zoom,(width/dp).roundToInt().coerceIn(1,640),(height/dp).roundToInt().coerceIn(1,640))
        navigating=true; invalidate()
    } }
    fun applyNavigation() { if(navigating) { navigating=false; request() } }
    fun cancelNavigation() { if(navigating) { navigating=false; desired=shown ?: desired; invalidate() } }
    private var frameStatus=if(enabled) MapStatus.LOADING else MapStatus.NEED_KEY
    private var nextLoad=Runnable { load() }
    private var downX=0f; private var downY=0f; private var lastX=0f; private var lastY=0f
    private var moved=false; private var pinch=false; private var picked=-1
    private var pinchScale=1f; private var pinchX=0f; private var pinchY=0f
    private var startFrame: MapFrame?=null
    private var liveX=0f; private var liveY=0f; private var liveScale=1f
    private var beforeDrag: Point?=null
    private val detector=ScaleGestureDetector(ctx,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(g: ScaleGestureDetector): Boolean { pinch=true; picked=-1; pinchScale=1f; return true }
        override fun onScale(g: ScaleGestureDetector): Boolean {
            pinchScale*=g.scaleFactor; pinchX=g.focusX; pinchY=g.focusY
            if(navigating) { liveScale=pinchScale.coerceIn(0.125f,8f); liveX=0f; liveY=0f; invalidate() }
            return true
        }
    })
    init {
        isClickable=true; isFocusable=true
        detector.isQuickScaleEnabled=false; detector.isStylusScaleEnabled=false
        contentDescription="מפת אזור. הקש כדי להוסיף פינה, גרור פינה כדי לערוך אותה."
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(w<=0 || h<=0) return
        val mw=(w/dp).roundToInt().coerceIn(1,640); val mh=(h/dp).roundToInt().coerceIn(1,640)
        if(desired==null) {
            desired=initialCamera?.let { MapFrame.frame(it.center,it.zoom,mw,mh) } ?: MapFrame.fit(points,mw,mh)
            if(enabled && !manual) request()
        }
        // Keep the exact raster/frame through window resizes; both use the same view transform.
        invalidate()
    }
    override fun onDetachedFromWindow() {
        serial++; removeCallbacks(nextLoad); pending?.cancel(true); pending=null
        pixels=null; shown=null; loaded=false
        super.onDetachedFromWindow()
    }
    fun retry() { if(enabled && !navigating && !dirty) { manual=false; failedCamera?.let { desired=it }; request() } else if(!enabled) state(MapStatus.NEED_KEY) }
    fun useGrid() {
        serial++; removeCallbacks(nextLoad); pending?.cancel(true); pending=null
        manual=true; pixels=null; shown=null; loaded=false
        state(MapStatus.NEED_KEY)
    }
    fun isLoaded(): Boolean=loaded && pixels!=null && shown!=null
    fun zoom(steps: Int) {
        val f=desired ?: return
        if(!manual && !navigating) return
        desired=f.zoomAt(steps,f.width/2.0,f.height/2.0)
        invalidate()
    }
    fun center(p: Point,zoom: Int=16) {
        val f=desired ?: return
        desired=MapFrame.frame(p,zoom,f.width,f.height)
        if(enabled && !manual && !navigating) request() else invalidate()
    }
    fun addPoint(p: Point) { if(points.size<100 && p.valid) { points+=p; changed(); settled(); invalidate() } }
    fun undo() { if(points.isNotEmpty()) points.removeAt(points.lastIndex); changed(); settled(); invalidate() }
    fun clear() { points.clear(); changed(); settled(); invalidate() }
    private fun state(s: MapStatus) { frameStatus=s; onStatus(s); invalidate() }
    private fun request() {
        if(!enabled || manual) return
        if(desired==shown && pixels!=null) {
            serial++; removeCallbacks(nextLoad); pending?.cancel(true); pending=null; loaded=true; dirty=false
            failedCamera=null; state(MapStatus.READY); return
        }
        // Scope all refreshes to editor interactions. Each burst of zoom taps sends at most one image request.
        serial++; removeCallbacks(nextLoad); pending?.cancel(true); pending=null; dirty=true
        state(MapStatus.LOADING); postDelayed(nextLoad,300L)
    }
    private fun load() {
        val camera=desired ?: return
        val generation=serial
        pending=AndroidState.io.submit {
            val result=runCatching { layer.load(camera) }.getOrElse { MapImage(MapStatus.INVALID) }
            post {
                if(generation!=serial || !isAttachedToWindow || manual) return@post
                val image=result.bitmap
                dirty=false; pending=null
                if(result.status==MapStatus.READY && image!=null) {
                    shown=camera; pixels=image; loaded=true; failedCamera=null; state(MapStatus.READY); settled()
                } else {
                    if(image!=null) image.recycle()
                    failedCamera=camera
                    desired=shown ?: camera
                    state(result.status.takeUnless { it==MapStatus.READY } ?: MapStatus.INVALID)
                }
            }
        }
    }
    private fun viewport(): MapFrame?=if (!manual && shown!=null) shown else desired.takeIf { manual }
    private fun previewFrame(): MapFrame?=if(navigating || dirty) desired else shown
    internal fun screenPosition(p: Point): PairXY?=(previewFrame() ?: viewport())?.let { camera ->
        PairXY((pinchX+(x(p,camera)-pinchX)*liveScale+liveX).toDouble(),(pinchY+(y(p,camera)-pinchY)*liveScale+liveY).toDouble())
    }
    private fun x(p: Point,camera: MapFrame)=(camera.pixel(p).x*width/camera.width).toFloat()
    private fun y(p: Point,camera: MapFrame)=(camera.pixel(p).y*height/camera.height).toFloat()
    private fun point(x: Float,y: Float,camera: MapFrame): Point=camera.at(x*camera.width.toDouble()/width,y*camera.height.toDouble()/height)
    override fun onDraw(canvas: Canvas) {
        val original=shown
        val bmp=pixels
        canvas.drawColor(Color.rgb(232,237,228))
        if(bmp!=null && !manual && original!=null) {
            val f=previewFrame() ?: original
            val isPreview=f!=original || liveX!=0f || liveY!=0f || liveScale!=1f
            paint.style=Paint.Style.FILL; paint.color=Color.WHITE
            if(!isPreview) canvas.drawBitmap(bmp,null,RectF(0f,0f,width.toFloat(),height.toFloat()),paint)
            canvas.save()
            canvas.clipRect(0f,0f,width.toFloat(),editableHeight())
            if(isPreview) {
                canvas.translate(liveX,liveY)
                canvas.scale(liveScale,liveScale,pinchX,pinchY)
                val a=original.at(0.0,0.0); val b=original.at(original.width.toDouble(),original.height.toDouble())
                canvas.drawBitmap(bmp,null,RectF(x(a,f),y(a,f),x(b,f),y(b,f)),paint)
            }
            prior.forEach { polygon(canvas,it.vertices,false,f) }; polygon(canvas,points,true,f)
            canvas.restore()
            // Provider attribution is always drawn intact in its original full-width band, not zoomed, cropped or overlaid.
            if(isPreview) {
                canvas.save(); canvas.clipRect(0f,editableHeight(),width.toFloat(),height.toFloat())
                paint.style=Paint.Style.FILL; paint.color=Color.WHITE
                canvas.drawBitmap(bmp,null,RectF(0f,0f,width.toFloat(),height.toFloat()),paint)
                canvas.restore()
            }
        } else if(manual) viewport()?.let { f ->
            drawGrid(canvas,f); prior.forEach { polygon(canvas,it.vertices,false,f) }; polygon(canvas,points,true,f)
        }
        if(bmp==null && !manual) {
            paint.style=Paint.Style.FILL; paint.color=Color.rgb(73,90,79); paint.textSize=15*dp
            val text=if(frameStatus==MapStatus.LOADING) "טוען מפת רחובות…" else "מפת רחובות לא זמינה"
            canvas.drawText(text,(width-paint.measureText(text))/2,height*0.5f,paint)
        }
    }
    private fun editableHeight()=(height-32*dp).coerceAtLeast(1f)
    private fun drawGrid(canvas: Canvas,f: MapFrame) {
        val hi=f.at(f.width.toDouble(),0.0); val lo=f.at(0.0,f.height.toDouble())
        val step=when(f.zoom) {in 6..8->0.5;in 9..11->0.1;in 12..14->0.02;else->0.002}
        paint.style=Paint.Style.STROKE; paint.strokeWidth=dp; paint.color=Color.rgb(190,208,191)
        var q=floor(lo.lon/step)*step
        while(q<=hi.lon) { val xx=x(Point(f.center.lat,q),f); canvas.drawLine(xx,0f,xx,height.toFloat(),paint); q+=step }
        q=floor(lo.lat/step)*step
        while(q<=hi.lat) { val yy=y(Point(q,f.center.lon),f); canvas.drawLine(0f,yy,width.toFloat(),yy,paint); q+=step }
        paint.style=Paint.Style.FILL; paint.textSize=12*dp; paint.color=Color.rgb(52,81,64)
        canvas.drawText("רשת קואורדינטות",12*dp,21*dp,paint)
    }
    private fun polygon(canvas: Canvas,v: List<Point>,current: Boolean,f: MapFrame) {
        if(v.isEmpty()) return
        val path=Path()
        v.forEachIndexed { i,p -> if(i==0) path.moveTo(x(p,f),y(p,f)) else path.lineTo(x(p,f),y(p,f)) }
        if(v.size>=3) {
            path.close(); paint.style=Paint.Style.FILL; paint.color=if(current) 0x39006A58 else 0x24326C92
            canvas.drawPath(path,paint)
        }
        paint.style=Paint.Style.STROKE; paint.strokeWidth=dp*if(current) 2.6f else 1.7f
        paint.color=if(current) Color.rgb(0,88,66) else Color.rgb(29,78,131); canvas.drawPath(path,paint)
        if(current) v.forEach { p ->
            val xx=x(p,f); val yy=y(p,f)
            paint.style=Paint.Style.FILL; paint.color=Color.WHITE; canvas.drawCircle(xx,yy,dp*8,paint)
            paint.color=Color.rgb(0,88,66); canvas.drawCircle(xx,yy,dp*5.4f,paint)
        }
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if(e.actionMasked==MotionEvent.ACTION_DOWN && (if(navigating) desired==null || e.y>editableHeight() else viewport()==null || (!manual && (dirty || e.y>editableHeight())))) return false
        detector.onTouchEvent(e)
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val f=(if(navigating) desired else viewport()) ?: return false; startFrame=f
                downX=e.x; downY=e.y; lastX=e.x; lastY=e.y; moved=false; pinch=false; pinchScale=1f
                liveX=0f; liveY=0f; liveScale=1f
                picked=if(navigating) -1 else points.indices.minByOrNull { i -> hypot(x(points[i],f)-e.x,y(points[i],f)-e.y) }
                    ?.takeIf { i -> hypot(x(points[i],f)-e.x,y(points[i],f)-e.y)<14*dp } ?: -1
                beforeDrag=points.getOrNull(picked)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if(picked>=0 && beforeDrag!=null) { points[picked]=beforeDrag!!; changed(); invalidate() }
                pinch=true; picked=-1
            }
            MotionEvent.ACTION_MOVE -> if(!pinch && !detector.isInProgress && e.pointerCount==1) {
                val f=startFrame ?: return true
                if(hypot(e.x-downX,e.y-downY)>clickSlop) moved=true
                lastX=e.x; lastY=e.y
                if(navigating && moved) { liveX=e.x-downX; liveY=e.y-downY; invalidate() }
                if(moved && picked>=0 && (manual || e.y<editableHeight())) {
                    points[picked]=point(e.x,e.y,f); changed(); invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val f=startFrame
                liveX=0f; liveY=0f; liveScale=1f
                if(f!=null) {
                    if(pinch) {
                        val steps=log2(pinchScale.coerceAtLeast(0.1f)).roundToInt().coerceIn(-3,3)
                        if(steps!=0 && (navigating || manual)) { desired=f.zoomAt(steps,pinchX*f.width.toDouble()/width,pinchY*f.height.toDouble()/height); invalidate() }
                    } else if(moved && picked<0 && (navigating || manual)) {
                        desired=f.panBy((lastX-downX)*f.width.toDouble()/width,(lastY-downY)*f.height.toDouble()/height); invalidate()
                    } else if(!navigating && moved && picked>=0) {
                        settled()
                    } else if(!navigating && !moved && picked<0 && (manual || e.y<editableHeight())) {
                        addPoint(point(e.x,e.y,f)); performClick()
                    }
                }
                startFrame=null; beforeDrag=null; invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                if(picked>=0 && beforeDrag!=null) { points[picked]=beforeDrag!!; changed(); invalidate() }
                liveX=0f; liveY=0f; liveScale=1f; invalidate()
                startFrame=null; beforeDrag=null; parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

}
