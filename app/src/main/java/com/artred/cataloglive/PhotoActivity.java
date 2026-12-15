package com.artred.cataloglive;

import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import java.io.IOException;
import java.util.concurrent.*;

/** Only decode the visible rectangle, even for very tall product sheets. */
public final class PhotoActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private BitmapRegionDecoder decoder;
    private String source;
    private Viewer viewer;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        RequestLimits.init(this);
        source = getIntent().getStringExtra("source");
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        MainActivity.applyInsets(root);
        viewer = new Viewer();
        root.addView(viewer);
        android.widget.Button close = new android.widget.Button(this);
        close.setText("Close");
        close.setOnClickListener(v -> finish());
        root.addView(close,new android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END));
        setContentView(root);
        io.execute(() -> {
            try {
                String path = new MediaCache(getCacheDir()).get(source,false).getPath();
                decoder = BitmapRegionDecoder.newInstance(path,false);
                if (decoder == null) throw new IOException();
                int w = decoder.getWidth(), h = decoder.getHeight();
                android.util.Log.i(PublicSite.LOG,"Region viewer "+w+"x"+h);
                viewer.post(() -> { viewer.w=w; viewer.h=h; viewer.reset(); });
            } catch (IOException | RuntimeException error) { viewer.post(viewer::failed); }
        });
    }
    @Override protected void onDestroy() {
        io.execute(() -> { if (decoder != null) decoder.recycle(); });
        io.shutdown();
        super.onDestroy();
    }

    private final class Viewer extends View {
        int w,h;
        float scale,min,x,y;
        boolean busy,dirty;
        Bitmap tile;
        Rect region;
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final ScaleGestureDetector pinch;
        final GestureDetector gestures;
        String message = "Loading image…";

        Viewer() {
            super(PhotoActivity.this);
            setBackgroundColor(Color.WHITE);
            paint.setTextSize(16*getResources().getDisplayMetrics().scaledDensity);
            paint.setTextAlign(Paint.Align.CENTER);
            pinch = new ScaleGestureDetector(getContext(),new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScale(ScaleGestureDetector d) {
                    zoom(d.getScaleFactor(),d.getFocusX(),d.getFocusY());
                    return true;
                }
            });
            gestures = new GestureDetector(getContext(),new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    zoom(scale>min*1.1f ? min/scale : 2.5f,e.getX(),e.getY());
                    return true;
                }
                @Override public boolean onScroll(MotionEvent a,MotionEvent b,float dx,float dy) {
                    if (!pinch.isInProgress()) { x-=dx; y-=dy; refresh(); }
                    return true;
                }
            });
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (w>0) { pinch.onTouchEvent(e); gestures.onTouchEvent(e); }
            return true;
        }
        @Override protected void onSizeChanged(int a,int b,int c,int d) { reset(); }
        void reset() {
            if (w==0 || getWidth()==0) return;
            min=scale=(float)getWidth()/w;
            x=y=0;
            refresh();
        }
        void zoom(float factor,float fx,float fy) {
            float next=Math.max(min,Math.min(min*6,scale*factor));
            x=fx-(fx-x)*next/scale;
            y=fy-(fy-y)*next/scale;
            scale=next;
            refresh();
        }
        float clamp(float offset,float space) { return space>0 ? space/2 : Math.max(space,Math.min(0,offset)); }
        void failed() { message="Image unavailable. Close and retry."; invalidate(); }
        void refresh() {
            x=clamp(x,getWidth()-scale*w);
            y=clamp(y,getHeight()-scale*h);
            invalidate();
            if (busy) { dirty=true; return; }
            if (io.isShutdown()) return;
            busy=true;
            dirty=false;
            Rect r=new Rect(Math.max(0,(int)(-x/scale)),Math.max(0,(int)(-y/scale)),
                    Math.min(w,(int)Math.ceil((getWidth()-x)/scale)),Math.min(h,(int)Math.ceil((getHeight()-y)/scale)));
            io.execute(() -> {
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inSampleSize=1;
                while (Math.max(r.width(),r.height())/opts.inSampleSize>3072) opts.inSampleSize*=2;
                try {
                    Bitmap b=decoder.decodeRegion(r,opts);
                    post(() -> {
                        busy=false;
                        region=r;
                        tile=b;
                        if (b==null) failed();
                        invalidate();
                        if (dirty) refresh();
                    });
                } catch (RuntimeException bad) { post(this::failed); }
            });
        }
        @Override protected void onDraw(Canvas canvas) {
            if (tile==null) canvas.drawText(message,getWidth()/2f,getHeight()/2f,paint);
            else canvas.drawBitmap(tile,null,new RectF(x+region.left*scale,y+region.top*scale,
                    x+region.right*scale,y+region.bottom*scale),paint);
        }
    }
}
