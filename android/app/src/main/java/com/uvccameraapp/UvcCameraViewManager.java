package com.uvccameraapp;

import com.facebook.react.uimanager.SimpleViewManager;
import com.facebook.react.uimanager.ThemedReactContext;
import com.facebook.react.uimanager.annotations.ReactProp;
import com.facebook.react.common.MapBuilder;

import java.util.Map;

public class UvcCameraViewManager extends SimpleViewManager<UvcCameraView> {
    
    public static final String REACT_CLASS = "UvcCameraView";
    
    @Override
    public String getName() {
        return REACT_CLASS;
    }
    
    @Override
    public UvcCameraView createViewInstance(ThemedReactContext context) {
        return new UvcCameraView(context);
    }
    
    @ReactProp(name = "enabled")
    public void setEnabled(UvcCameraView view, boolean enabled) {
        view.setEnabled(enabled);
    }
    
    @Override
    public Map getExportedCustomBubblingEventTypeConstants() {
        return MapBuilder.builder()
            .put("onSurfaceReady", MapBuilder.of("phasedRegistrationNames", 
                MapBuilder.of("bubbled", "onSurfaceReady")))
            .put("onSurfaceChanged", MapBuilder.of("phasedRegistrationNames", 
                MapBuilder.of("bubbled", "onSurfaceChanged")))
            .put("onSurfaceDestroyed", MapBuilder.of("phasedRegistrationNames", 
                MapBuilder.of("bubbled", "onSurfaceDestroyed")))
            .build();
    }
}
