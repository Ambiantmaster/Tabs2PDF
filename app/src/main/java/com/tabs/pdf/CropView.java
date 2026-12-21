package com.tabs.pdf;
import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

public class CropView extends View {
    private static final float MIN_CROP_PX = 20f;
    private Bitmap bitmap;
    private final RectF imageRect = new RectF(), cropRect = new RectF();
    private float touchRadius, lastX, lastY;
    private int activeHandle = -1;
    private final Paint pRect, pDim, pHandle, pHandleRing;
    public interface OnCropChangedListener { void onCropChanged(float x0, float y0, float w, float h); }
    private OnCropChangedListener listener;

    public CropView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        touchRadius = 40f * d;
        pRect = new Paint(Paint.ANTI_ALIAS_FLAG); pRect.setStyle(Paint.Style.STROKE); pRect.setStrokeWidth(3f * d); pRect.setColor(0xFF00E676);
        pDim = new Paint(); pDim.setStyle(Paint.Style.FILL); pDim.setColor(0x99000000);
        pHandle = new Paint(Paint.ANTI_ALIAS_FLAG); pHandle.setStyle(Paint.Style.FILL); pHandle.setColor(0xFFFFFFFF);
        pHandleRing = new Paint(Paint.ANTI_ALIAS_FLAG); pHandleRing.setStyle(Paint.Style.STROKE); pHandleRing.setStrokeWidth(2f * d); pHandleRing.setColor(0xFF00E676);
    }
    public void setOnCropChangedListener(OnCropChangedListener l) { this.listener = l; }
    public boolean hasBitmap() { return bitmap != null; }
    public void setBitmap(Bitmap bmp) {
        this.bitmap = bmp;
        if (bmp != null && cropRect.isEmpty()) { cropRect.set(bmp.getWidth()*0.02f, bmp.getHeight()*0.635f, bmp.getWidth()*0.72f, bmp.getHeight()); clampCrop(); }
        layoutImage(); invalidate();
    }
    public void setCropNormalized(float x0, float y0, float w, float h) {
        if (bitmap == null) return;
        float bw = bitmap.getWidth(), bh = bitmap.getHeight();
        cropRect.set(x0*bw, y0*bh, (x0+w)*bw, (y0+h)*bh); clampCrop(); invalidate();
    }
    public void selectWholeFrame() {
        if (bitmap == null) return;
        cropRect.set(0, 0, bitmap.getWidth(), bitmap.getHeight()); invalidate(); notifyChanged();
    }
    public float[] getCropNormalized() {
        if (bitmap == null) return new float[]{0f, 0f, 1f, 1f};
        float bw = bitmap.getWidth(), bh = bitmap.getHeight();
        return new float[]{cropRect.left/bw, cropRect.top/bh, cropRect.width()/bw, cropRect.height()/bh};
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { super.onSizeChanged(w, h, oldw, oldh); layoutImage(); }
    private void layoutImage() {
        if (bitmap == null || getWidth() == 0 || getHeight() == 0) return;
        float s = Math.min(getWidth()/(float)bitmap.getWidth(), getHeight()/(float)bitmap.getHeight());
        float dw = bitmap.getWidth()*s, dh = bitmap.getHeight()*s;
        imageRect.set((getWidth()-dw)/2f, (getHeight()-dh)/2f, (getWidth()+dw)/2f, (getHeight()+dh)/2f);
    }
    private float scale() { return (bitmap == null || bitmap.getWidth() == 0) ? 1f : imageRect.width() / bitmap.getWidth(); }
    private void clampCrop() {
        if (bitmap == null) return;
        float bw = bitmap.getWidth(), bh = bitmap.getHeight(), min = MIN_CROP_PX;
        cropRect.left = Math.max(0, Math.min(cropRect.left, bw - min));
        cropRect.top = Math.max(0, Math.min(cropRect.top, bh - min));
        cropRect.right = Math.max(cropRect.left + min, Math.min(cropRect.right, bw));
        cropRect.bottom = Math.max(cropRect.top + min, Math.min(cropRect.bottom, bh));
    }
    @Override protected void onDraw(Canvas c) {
        c.drawColor(0xFF121212);
        if (bitmap == null) return;
        c.drawBitmap(bitmap, null, imageRect, null);
        float s = scale();
        RectF cv = new RectF(imageRect.left+cropRect.left*s, imageRect.top+cropRect.top*s, imageRect.left+cropRect.right*s, imageRect.top+cropRect.bottom*s);
        Path p = new Path(); p.addRect(imageRect, Path.Direction.CW); p.addRect(cv, Path.Direction.CCW); c.drawPath(p, pDim);
        c.drawRect(cv, pRect);
        float hr = 9f * getResources().getDisplayMetrics().density;
        float[] hx = {cv.left, cv.right, cv.left, cv.right}, hy = {cv.top, cv.top, cv.bottom, cv.bottom};
        for (int i=0; i<4; i++) { c.drawCircle(hx[i], hy[i], hr, pHandle); c.drawCircle(hx[i], hy[i], hr, pHandleRing); }
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (bitmap == null) return false;
        float x = e.getX(), y = e.getY(), s = scale();
        RectF cv = new RectF(imageRect.left+cropRect.left*s, imageRect.top+cropRect.top*s, imageRect.left+cropRect.right*s, imageRect.top+cropRect.bottom*s);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                float r = touchRadius;
                if (dist(x,y,cv.left,cv.top)<r) activeHandle=0; else if (dist(x,y,cv.right,cv.top)<r) activeHandle=1;
                else if (dist(x,y,cv.left,cv.bottom)<r) activeHandle=2; else if (dist(x,y,cv.right,cv.bottom)<r) activeHandle=3;
                else if (cv.contains(x,y)) activeHandle=4; else activeHandle=-1;
                lastX=x; lastY=y; return activeHandle>=0;
            case MotionEvent.ACTION_MOVE:
                if (activeHandle<0) return false;
                float dx=(x-lastX)/s, dy=(y-lastY)/s;
                if (activeHandle==0){cropRect.left+=dx;cropRect.top+=dy;} else if(activeHandle==1){cropRect.right+=dx;cropRect.top+=dy;}
                else if(activeHandle==2){cropRect.left+=dx;cropRect.bottom+=dy;} else if(activeHandle==3){cropRect.right+=dx;cropRect.bottom+=dy;}
                else { cropRect.offset(dx,dy); float bw=bitmap.getWidth(), bh=bitmap.getHeight();
                    if(cropRect.left<0) cropRect.offset(-cropRect.left,0); if(cropRect.top<0) cropRect.offset(0,-cropRect.top);
                    if(cropRect.right>bw) cropRect.offset(bw-cropRect.right,0); if(cropRect.bottom>bh) cropRect.offset(0,bh-cropRect.bottom); }
                clampCrop(); lastX=x; lastY=y; invalidate(); notifyChanged(); return true;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: activeHandle=-1; return true;
        }
        return false;
    }
    private void notifyChanged() { if (listener != null) { float[] r = getCropNormalized(); listener.onCropChanged(r[0], r[1], r[2], r[3]); } }
    private float dist(float x1, float y1, float x2, float y2) { return (float) Math.hypot(x1 - x2, y1 - y2); }
}
