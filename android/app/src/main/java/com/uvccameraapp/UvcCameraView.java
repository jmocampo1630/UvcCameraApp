package com.uvccameraapp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.view.TextureView;
import android.util.Log;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.ReactContext;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.uimanager.events.RCTEventEmitter;

public class UvcCameraView extends TextureView implements TextureView.SurfaceTextureListener {
    private static final String TAG = "UvcCameraView";
    
    private ReactContext reactContext;
    
    public UvcCameraView(Context context) {
        super(context);
        init(context);
    }
    
    public UvcCameraView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }
    
    public UvcCameraView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init(context);
    }
    
    private void init(Context context) {
        this.reactContext = (ReactContext) context;
        setSurfaceTextureListener(this);
        Log.d(TAG, "UvcCameraView initialized");
    }
    
    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        Log.d(TAG, "Surface texture available: " + width + "x" + height);
        
        // Add a simple test pattern to verify the surface is working
        Canvas canvas = lockCanvas();
        if (canvas != null) {
            canvas.drawColor(0xFF00FF00); // Green background to show surface is active
            unlockCanvasAndPost(canvas);
        }
        
        // Surface is ready for rendering
        sendEvent("onSurfaceReady", createEventData(width, height));
    }
    
    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        Log.d(TAG, "Surface texture size changed: " + width + "x" + height);
        sendEvent("onSurfaceChanged", createEventData(width, height));
    }
    
    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        Log.d(TAG, "Surface texture destroyed");
        sendEvent("onSurfaceDestroyed", null);
        return true;
    }
    
    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
        // Called when the surface texture is updated with new content
        // This would be called for each frame
    }
    
    public SurfaceTexture getSurfaceTexture() {
        return getSurfaceTexture();
    }
    
    private WritableMap createEventData(int width, int height) {
        WritableMap eventData = Arguments.createMap();
        eventData.putInt("width", width);
        eventData.putInt("height", height);
        return eventData;
    }
    
    private void sendEvent(String eventName, WritableMap eventData) {
        if (reactContext != null) {
            reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
                getId(),
                eventName,
                eventData
            );
        }
    }
}
