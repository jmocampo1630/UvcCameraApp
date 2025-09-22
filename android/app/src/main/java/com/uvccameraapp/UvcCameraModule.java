package com.uvccameraapp;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbConstants;
import android.os.Build;
import android.util.Log;
import android.view.Surface;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CameraCaptureSession;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.modules.core.DeviceEventManagerModule;

import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;

public class UvcCameraModule extends ReactContextBaseJavaModule {
    private static final String TAG = "UvcCameraModule";
    private static final String ACTION_USB_PERMISSION = "com.uvccameraapp.USB_PERMISSION";
    
    private UsbManager usbManager;
    private UsbDevice usbDevice;
    private boolean isStreaming = false;
    private PendingIntent permissionIntent;
    
    // UVC Camera objects
    private UsbDeviceConnection usbConnection;
    private UsbInterface usbInterface;
    private UsbEndpoint usbEndpoint;
    private Thread videoCaptureThread;
    private int errorCount = 0;
    private int actualInterfaceId = -1; // Store the actual interface ID where endpoint was found
    
    public UvcCameraModule(ReactApplicationContext reactContext) {
        super(reactContext);
        usbManager = (UsbManager) reactContext.getSystemService(Context.USB_SERVICE);
        permissionIntent = PendingIntent.getBroadcast(reactContext, 0, 
            new Intent(ACTION_USB_PERMISSION), 
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        
        // Register USB permission receiver
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            reactContext.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            reactContext.registerReceiver(usbReceiver, filter);
        }
    }
    
    @Override
    public String getName() {
        return "UvcCameraModule";
    }
    
    @ReactMethod
    public void checkUsbDevices(Promise promise) {
        try {
            HashMap<String, UsbDevice> deviceList = usbManager.getDeviceList();
            WritableMap result = Arguments.createMap();
            
            for (UsbDevice device : deviceList.values()) {
                // Check if device is a UVC camera (USB Video Class)
                if (isUvcCamera(device)) {
                    WritableMap deviceInfo = Arguments.createMap();
                    deviceInfo.putString("deviceName", device.getDeviceName());
                    deviceInfo.putString("productName", device.getProductName());
                    deviceInfo.putInt("vendorId", device.getVendorId());
                    deviceInfo.putInt("productId", device.getProductId());
                    result.putMap("uvcDevice", deviceInfo);
                    
                    this.usbDevice = device;
                    
                    // Also check if we already have permission for this device
                    boolean hasPermission = usbManager.hasPermission(device);
                    result.putBoolean("hasPermission", hasPermission);
                    
                    break;
                }
            }
            
            promise.resolve(result);
        } catch (Exception e) {
            promise.reject("USB_ERROR", "Failed to check USB devices", e);
        }
    }
    
    @ReactMethod
    public void requestPermission(Promise promise) {
        if (usbDevice == null) {
            promise.reject("NO_DEVICE", "No UVC device found");
            return;
        }
        
        if (usbManager.hasPermission(usbDevice)) {
            promise.resolve("Permission already granted");
        } else {
            usbManager.requestPermission(usbDevice, permissionIntent);
            promise.resolve("Permission requested");
        }
    }
    
    @ReactMethod
    public void startStreaming(Promise promise) {
        try {
            if (usbDevice == null) {
                promise.reject("NO_DEVICE", "No UVC device found");
                return;
            }
            
            if (!usbManager.hasPermission(usbDevice)) {
                promise.reject("NO_PERMISSION", "USB permission not granted");
                return;
            }
            
            // Open USB connection
            usbConnection = usbManager.openDevice(usbDevice);
            if (usbConnection == null) {
                promise.reject("CONNECTION_ERROR", "Failed to open USB device connection");
                return;
            }
            
            // Find UVC Video Streaming interface (not control interface)
            Log.d(TAG, "Device has " + usbDevice.getInterfaceCount() + " interfaces");
            for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
                UsbInterface intf = usbDevice.getInterface(i);
                Log.d(TAG, "Interface " + i + ": class=" + intf.getInterfaceClass() + 
                     ", subclass=" + intf.getInterfaceSubclass() + 
                     ", protocol=" + intf.getInterfaceProtocol() +
                     ", endpoints=" + intf.getEndpointCount());
               
                // Look for UVC Video Streaming interface (class=14, subclass=2)
                if (intf.getInterfaceClass() == 14 && intf.getInterfaceSubclass() == 2) {
                    usbInterface = intf;
                    Log.d(TAG, "Selected UVC Video Streaming interface " + i);
                    break;
                }
            }
            
            // If no Video Streaming interface found, try any UVC interface as fallback
            if (usbInterface == null) {
                for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
                    UsbInterface intf = usbDevice.getInterface(i);
                    if (intf.getInterfaceClass() == 14) { // Any UVC interface
                        usbInterface = intf;
                        Log.d(TAG, "Using fallback UVC interface " + i + " (subclass=" + intf.getInterfaceSubclass() + ")");
                        break;
                    }
                }
            }
            
            if (usbInterface == null) {
                promise.reject("INTERFACE_ERROR", "No UVC interface found");
                return;
            }
            
            // Claim the interface
            if (!usbConnection.claimInterface(usbInterface, true)) {
                promise.reject("CLAIM_ERROR", "Failed to claim UVC interface");
                return;
            }
            
            // First try to set up video format if this is a Video Streaming interface
            if (usbInterface.getInterfaceSubclass() == 2) {
                Log.d(TAG, "Setting up video format for streaming interface");
                setupVideoFormat();
                
                // Try different alternate settings to activate the video endpoint
                if (!tryAlternateSettings()) {
                    Log.w(TAG, "Could not activate video streaming through alternate settings");
                }
                
                // Check endpoints again after format setup
                for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
                    UsbEndpoint endpoint = usbInterface.getEndpoint(i);
                    Log.d(TAG, "Post-setup Endpoint " + i + ": type=" + endpoint.getType() + 
                         ", direction=" + endpoint.getDirection() + 
                         ", address=0x" + Integer.toHexString(endpoint.getAddress()) +
                         ", maxPacketSize=" + endpoint.getMaxPacketSize());
                }
            }
            
            // Find appropriate endpoint for video streaming
            Log.d(TAG, "Found " + usbInterface.getEndpointCount() + " endpoints in UVC interface");
            for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
                UsbEndpoint endpoint = usbInterface.getEndpoint(i);
                Log.d(TAG, "Endpoint " + i + ": type=" + endpoint.getType() + 
                     ", direction=" + endpoint.getDirection() + 
                     ", address=0x" + Integer.toHexString(endpoint.getAddress()) +
                     ", maxPacketSize=" + endpoint.getMaxPacketSize());
                
                // Look specifically for endpoint address 130 (0x82) as specified in camera info
                if (endpoint.getAddress() == 130 || endpoint.getAddress() == 0x82) {
                    usbEndpoint = endpoint;
                    Log.d(TAG, "Found target endpoint 130 (0x82) at index " + i);
                    break;
                }
                
                // Fallback: Prioritize ISOCHRONOUS (type=1) or BULK (type=2) endpoints for video
                if (usbEndpoint == null &&
                    (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC || 
                     endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) &&
                    endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
                    endpoint.getMaxPacketSize() > 64) { // Reasonable size for video
                    usbEndpoint = endpoint;
                    Log.d(TAG, "Selected fallback video endpoint " + i + " for streaming");
                }
            }
            
            if (usbEndpoint == null) {
                // Try any IN endpoint with decent packet size as fallback
                for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
                    UsbEndpoint endpoint = usbInterface.getEndpoint(i);
                    if (endpoint.getDirection() == UsbConstants.USB_DIR_IN && 
                        endpoint.getMaxPacketSize() > 16) {
                        usbEndpoint = endpoint;
                        Log.d(TAG, "Using fallback endpoint " + i + " (type=" + endpoint.getType() + 
                             ", size=" + endpoint.getMaxPacketSize() + ")");
                        break;
                    }
                }
            }
            
            if (usbEndpoint == null) {
                Log.d(TAG, "No endpoint in Video Streaming interface, trying other interfaces");
                
                for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
                    UsbInterface intf = usbDevice.getInterface(i);
                    if (intf.getEndpointCount() > 0) {
                        Log.d(TAG, "Interface " + i + " has " + intf.getEndpointCount() + " endpoints");
                        for (int j = 0; j < intf.getEndpointCount(); j++) {
                            UsbEndpoint ep = intf.getEndpoint(j);
                            Log.d(TAG, "Interface " + i + " endpoint " + j + ": type=" + ep.getType() + 
                                 ", direction=" + ep.getDirection() + ", size=" + ep.getMaxPacketSize());
                            if (ep.getDirection() == UsbConstants.USB_DIR_IN && ep.getMaxPacketSize() > 64) {
                                // Release current interface and claim this one
                                usbConnection.releaseInterface(usbInterface);
                                if (usbConnection.claimInterface(intf, true)) {
                                    usbInterface = intf;
                                    usbEndpoint = ep;
                                    actualInterfaceId = i; // Store the actual interface index
                                    Log.d(TAG, "Using alternative interface " + i + " endpoint " + j);
                                    Log.d(TAG, "Updated usbInterface to ID: " + actualInterfaceId + " (intf.getId()=" + intf.getId() + ")");
                                    break;
                                }
                            }
                        }
                        if (usbEndpoint != null) break;
                    }
                }
            }
            
            if (usbEndpoint == null) {
                promise.reject("ENDPOINT_ERROR", "No suitable endpoint found after trying all interfaces");
                return;
            }
            
            Log.d(TAG, "UVC Camera connection established successfully");
            Log.d(TAG, "Endpoint: " + usbEndpoint.getAddress() + ", maxPacketSize: " + usbEndpoint.getMaxPacketSize());
            Log.d(TAG, "Final interface used: " + usbInterface.getId() + " (class=" + usbInterface.getInterfaceClass() + 
                 ", subclass=" + usbInterface.getInterfaceSubclass() + ", endpoints=" + usbInterface.getEndpointCount() + ")");
            
            // Try starting without streaming command first
            Log.d(TAG, "Attempting to start streaming without control command");
            
            // Start with YUY2 optimized capture since that's the primary format for this camera
            if (startYuy2OptimizedCapture()) {
                Log.d(TAG, "YUY2 optimized capture started successfully");
                isStreaming = true;
                errorCount = 0;
                sendEvent("onStreamingStarted", null);
                promise.resolve("UVC Camera streaming started with YUY2 format");
                return;
            }

            Log.w(TAG, "YUY2 optimized capture failed, stopping");
            promise.reject("STREAMING_ERROR", "Failed to start YUY2 capture");
            
        } catch (Exception e) {
            Log.e(TAG, "Error starting camera stream", e);
            promise.reject("STREAMING_ERROR", "Failed to start streaming: " + e.getMessage(), e);
        }
    }
    
    @ReactMethod
    public void stopStreaming(Promise promise) {
        try {
            isStreaming = false;
            
            // Send UVC streaming stop command
            if (usbConnection != null && usbInterface != null) {
                sendStreamingCommand(false);
            }
            
            // Stop video capture thread
            if (videoCaptureThread != null) {
                videoCaptureThread.interrupt();
                try {
                    videoCaptureThread.join(1000); // Wait up to 1 second
                } catch (InterruptedException e) {
                    Log.w(TAG, "Interrupted while waiting for video thread to stop");
                }
                videoCaptureThread = null;
            }
            
            if (usbConnection != null) {
                if (usbInterface != null) {
                    usbConnection.releaseInterface(usbInterface);
                }
                usbConnection.close();
                usbConnection = null;
            }
            
            usbInterface = null;
            usbEndpoint = null;
            
            Log.d(TAG, "UVC Camera connection closed");
            
            // Emit event to React Native
            sendEvent("onStreamingStopped", null);
            promise.resolve("UVC Camera streaming stopped");
            
        } catch (Exception e) {
            Log.e(TAG, "Error stopping camera stream", e);
            promise.reject("STREAMING_ERROR", "Failed to stop streaming: " + e.getMessage(), e);
        }
    }
    
    @ReactMethod
    public void isStreamingActive(Promise promise) {
        promise.resolve(isStreaming);
    }
    
    private boolean isUvcCamera(UsbDevice device) {
        // Check if device has Video class interface (class 14)
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            if (device.getInterface(i).getInterfaceClass() == 14) { // USB_CLASS_VIDEO
                return true;
            }
        }
        return false;
    }
    
    private void sendEvent(String eventName, WritableMap params) {
        getReactApplicationContext()
            .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
            .emit(eventName, params);
    }
    
    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                synchronized (this) {
                    UsbDevice device = (UsbDevice) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        if (device != null) {
                            Log.d(TAG, "USB permission granted for device " + device);
                            sendEvent("onUsbPermissionGranted", null);
                        }
                    } else {
                        Log.d(TAG, "USB permission denied for device " + device);
                        sendEvent("onUsbPermissionDenied", null);
                    }
                }
            }
        }
    };
    
    @Override
    public void onCatalystInstanceDestroy() {
        super.onCatalystInstanceDestroy();
        try {
            isStreaming = false;
            if (videoCaptureThread != null) {
                videoCaptureThread.interrupt();
            }
            if (usbConnection != null) {
                if (usbInterface != null) {
                    usbConnection.releaseInterface(usbInterface);
                }
                usbConnection.close();
            }
            getReactApplicationContext().unregisterReceiver(usbReceiver);
        } catch (Exception e) {
            Log.e(TAG, "Error cleaning up resources", e);
        }
    }
    
    private void startVideoCapture() {
        videoCaptureThread = new Thread(new Runnable() {
            @Override
            public void run() {
                // Use a larger buffer that's multiple of max packet size
                int bufferSize = usbEndpoint.getMaxPacketSize() * 4; // Use 4x packet size
                byte[] buffer = new byte[bufferSize];
                Log.d(TAG, "Starting video capture thread with buffer size: " + buffer.length);
                Log.d(TAG, "Endpoint type: " + usbEndpoint.getType() + ", address: 0x" + 
                     Integer.toHexString(usbEndpoint.getAddress()));
                Log.d(TAG, "Endpoint direction: " + usbEndpoint.getDirection());
                
                while (isStreaming && !Thread.currentThread().isInterrupted()) {
                    try {
                        int bytesRead = 0;
                        
                        // Try multiple approaches to read video data
                        bytesRead = -1;
                        
                        // Approach 1: Try bulk transfer (works for some cameras)
                        try {
                            bytesRead = usbConnection.bulkTransfer(usbEndpoint, buffer, buffer.length, 100);
                            if (bytesRead > 0) {
                                Log.v(TAG, "Bulk transfer successful");
                            }
                        } catch (Exception e) {
                            Log.v(TAG, "Bulk transfer failed: " + e.getMessage());
                        }
                        
                        // Approach 2: If bulk failed, try control transfer to trigger frame
                        if (bytesRead <= 0) {
                            try {
                                // Send GET_CUR request to trigger frame capture
                                byte[] frameRequest = new byte[1];
                                int controlResult = usbConnection.controlTransfer(
                                    0xA1, // bmRequestType (Class, Interface, Device-to-host)
                                    0x81, // bRequest (GET_CUR)
                                    0x0100, // wValue (VS_COMMIT_CONTROL)
                                    actualInterfaceId >= 0 ? actualInterfaceId : usbInterface.getId(), // wIndex - use correct interface
                                    frameRequest, // buffer
                                    frameRequest.length, // length
                                    1000 // timeout
                                );
                                
                                if (controlResult >= 0) {
                                    // Now try to read the frame data
                                    bytesRead = usbConnection.bulkTransfer(usbEndpoint, buffer, buffer.length, 100);
                                    if (bytesRead > 0) {
                                        Log.v(TAG, "Control+bulk transfer successful");
                                    }
                                }
                            } catch (Exception e) {
                                Log.v(TAG, "Control transfer approach failed: " + e.getMessage());
                            }
                        }
                        
                        // Approach 3: Try direct read with minimal timeout
                        if (bytesRead <= 0) {
                            try {
                                byte[] smallBuffer = new byte[512]; // Much smaller buffer
                                bytesRead = usbConnection.bulkTransfer(usbEndpoint, smallBuffer, smallBuffer.length, 1);
                                if (bytesRead > 0) {
                                    // Copy to main buffer
                                    System.arraycopy(smallBuffer, 0, buffer, 0, Math.min(bytesRead, buffer.length));
                                    Log.v(TAG, "Small buffer read successful");
                                }
                            } catch (Exception e) {
                                Log.v(TAG, "Small buffer read failed: " + e.getMessage());
                            }
                        }
                        
                        if (bytesRead > 0) {
                            Log.d(TAG, "Successfully read " + bytesRead + " bytes from UVC camera");
                            
                            // Process the video data - look for MJPEG or YUV frames
                            if (processVideoFrame(buffer, bytesRead)) {
                                Log.d(TAG, "Valid video frame processed");
                            }
                            
                            errorCount = 0; // Reset error count on success
                        } else if (bytesRead == 0) {
                            // No data available, this is normal for some cameras
                            Log.v(TAG, "No data available from endpoint");
                        } else {
                            Log.e(TAG, "Error reading from UVC camera: " + bytesRead);
                            errorCount++;
                            if (errorCount > 50) { // Increased tolerance
                                Log.e(TAG, "Too many read errors (" + errorCount + "), stopping capture");
                                break;
                            }
                        }
                        
                        // Adaptive delay based on success
                        if (bytesRead > 0) {
                            Thread.sleep(33); // 30 FPS when getting data
                        } else {
                            Thread.sleep(10); // Faster polling when no data
                        }
                        
                    } catch (InterruptedException e) {
                        Log.d(TAG, "Video capture thread interrupted");
                        break;
                    } catch (Exception e) {
                        Log.e(TAG, "Error in video capture thread", e);
                        break;
                    }
                }
                
                Log.d(TAG, "Video capture thread stopped");
            }
        });
        
        videoCaptureThread.start();
    }
    
    private void setupVideoFormat() {
        try {
            Log.d(TAG, "Setting up video format for OTG camera (VID:1112, PID:28815)");
            
            // Try both YUY2 (uncompressed) and MJPEG formats
            boolean formatSetupSuccess = false;
            
            // First try YUY2 format (index 1) as it's often more reliable
            if (setupSpecificFormat(1, 1, 614400, "YUY2 640x480")) {
                formatSetupSuccess = true;
                Log.d(TAG, "YUY2 format setup successful");
            }
            
            // If YUY2 failed, try MJPEG format (index 2)
            if (!formatSetupSuccess && setupSpecificFormat(2, 1, 921600, "MJPEG 640x480")) {
                formatSetupSuccess = true;
                Log.d(TAG, "MJPEG format setup successful");
            }
            
            // Try smaller resolution if 640x480 failed
            if (!formatSetupSuccess && setupSpecificFormat(1, 4, 153600, "YUY2 320x240")) {
                formatSetupSuccess = true;
                Log.d(TAG, "YUY2 320x240 format setup successful");
            }
            
            if (!formatSetupSuccess) {
                Log.w(TAG, "All format setup attempts failed, will try raw streaming");
            }
            
        } catch (Exception e) {
            Log.e(TAG, "Error setting up video format", e);
        }
    }
    
    private boolean setupSpecificFormat(int formatIndex, int frameIndex, int maxFrameSize, String formatName) {
        try {
            Log.d(TAG, "Trying " + formatName + " format (formatIdx:" + formatIndex + ", frameIdx:" + frameIndex + ")");
            
            // UVC Video Probe and Commit Controls
            byte[] commitData = new byte[26]; // UVC 1.1 videoCommitControl structure
            
            // bmHint - request format negotiation
            commitData[0] = 0x01;
            commitData[1] = 0x00;
            
            // bFormatIndex 
            commitData[2] = (byte) formatIndex;
            
            // bFrameIndex
            commitData[3] = (byte) frameIndex;
            
            // dwFrameInterval (333333 = 30fps)
            commitData[4] = (byte) 0x15;
            commitData[5] = (byte) 0x16;
            commitData[6] = (byte) 0x05;
            commitData[7] = (byte) 0x00;
            
            // dwMaxVideoFrameSize
            commitData[8] = (byte) (maxFrameSize & 0xFF);
            commitData[9] = (byte) ((maxFrameSize >> 8) & 0xFF);
            commitData[10] = (byte) ((maxFrameSize >> 16) & 0xFF);
            commitData[11] = (byte) ((maxFrameSize >> 24) & 0xFF);
            
            // dwMaxPayloadTransferSize (use endpoint max packet size)
            int maxPayload = 512; // Conservative default
            commitData[12] = (byte) (maxPayload & 0xFF);
            commitData[13] = (byte) ((maxPayload >> 8) & 0xFF);
            commitData[14] = (byte) ((maxPayload >> 16) & 0xFF);
            commitData[15] = (byte) ((maxPayload >> 24) & 0xFF);
            
            // Send PROBE control to negotiate format
            Log.d(TAG, "Sending PROBE control for " + formatName);
            int probeResult = usbConnection.controlTransfer(
                0x21, // bmRequestType (Class, Interface, Host to Device)
                0x01, // bRequest (SET_CUR)
                0x0100, // wValue (VS_PROBE_CONTROL << 8)
                1, // wIndex (video streaming interface index = 1)
                commitData,
                commitData.length,
                2000 // longer timeout
            );
            
            Log.d(TAG, "PROBE result for " + formatName + ": " + probeResult);
            
            if (probeResult >= 0) {
                // Get the negotiated parameters back
                byte[] response = new byte[26];
                int getResult = usbConnection.controlTransfer(
                    0xA1, // bmRequestType (Class, Interface, Device to Host)
                    0x81, // bRequest (GET_CUR)
                    0x0100, // wValue (VS_PROBE_CONTROL << 8)
                    1, // wIndex
                    response,
                    response.length,
                    1000
                );
                
                if (getResult >= 0) {
                    Log.d(TAG, "Camera accepted " + formatName + " format");
                    
                    // Send COMMIT control to confirm format
                    Thread.sleep(50);
                    Log.d(TAG, "Sending COMMIT control for " + formatName);
                    int commitResult = usbConnection.controlTransfer(
                        0x21, // bmRequestType (Class, Interface, Host to Device)
                        0x01, // bRequest (SET_CUR)
                        0x0200, // wValue (VS_COMMIT_CONTROL << 8)
                        1, // wIndex
                        commitData,
                        commitData.length,
                        2000
                    );
                    
                    Log.d(TAG, "COMMIT result for " + formatName + ": " + commitResult);
                    
                    if (commitResult >= 0) {
                        Log.d(TAG, formatName + " format committed successfully");
                        Thread.sleep(100); // Allow camera to configure
                        return true;
                    }
                }
            }
            
            return false;
            
        } catch (Exception e) {
            Log.e(TAG, "Error setting up " + formatName + " format", e);
            return false;
        }
    }
    
    private boolean sendStreamingCommand(boolean start) {
        try {
            // UVC Streaming control - VS_COMMIT_CONTROL
            byte[] data = new byte[26];
            
            if (start) {
                // Enable streaming with negotiated format parameters
                data[0] = 0x01; // bmHint
                data[1] = 0x00;
                data[2] = 0x01; // bFormatIndex (YUY2)
                data[3] = 0x01; // bFrameIndex (640x480)
                data[4] = 0x15; // dwFrameInterval (333333 for 30fps)
                data[5] = 0x16;
                data[6] = 0x05;
                data[7] = 0x00;
                // dwMaxVideoFrameSize (614400 for 640x480 YUY2)
                data[8] = 0x00;
                data[9] = 0x60;
                data[10] = 0x09;
                data[11] = 0x00;
                // dwMaxPayloadTransferSize
                data[12] = 0x00;
                data[13] = 0x14;
                data[14] = 0x00;
                data[15] = 0x00;
            } else {
                // Disable streaming - all zeros
                Arrays.fill(data, (byte) 0);
            }
            
            // Use the interface where we found the endpoint (Interface 2 in your case)
            UsbInterface targetInterface = null;
            
            // If we have the interface where the endpoint was found, use that
            if (usbInterface != null && actualInterfaceId >= 0) {
                targetInterface = usbInterface;
                Log.d(TAG, "Using interface " + actualInterfaceId + " where endpoint was found (stored ID)");
                Log.d(TAG, "usbInterface object details: class=" + usbInterface.getInterfaceClass() + 
                     ", subclass=" + usbInterface.getInterfaceSubclass() + ", endpoints=" + usbInterface.getEndpointCount());
            } else {
                // Fallback to standard video streaming interface
                UsbInterface videoStreamingInterface = usbDevice.getInterface(1);
                if (videoStreamingInterface != null && videoStreamingInterface.getInterfaceClass() == 14 && 
                    videoStreamingInterface.getInterfaceSubclass() == 2) {
                    targetInterface = videoStreamingInterface;
                    Log.d(TAG, "Using fallback video streaming interface 1");
                }
            }
            
            if (targetInterface == null) {
                Log.e(TAG, "Could not find Video Streaming interface for control command");
                return false;
            }
            
            // Send VS_COMMIT_CONTROL to the correct interface
            int result = usbConnection.controlTransfer(
                0x21, // bmRequestType (Class, Interface, Host-to-device)  
                0x01, // bRequest (SET_CUR)
                0x0200, // wValue (VS_COMMIT_CONTROL << 8)
                actualInterfaceId >= 0 ? actualInterfaceId : targetInterface.getId(), // Use stored interface ID
                data, // data
                data.length, // wLength
                5000 // timeout
            );
            
            int usedInterfaceId = actualInterfaceId >= 0 ? actualInterfaceId : targetInterface.getId();
            Log.d(TAG, "Streaming command result: " + result + " (interface: " + usedInterfaceId + ")");
            
            // If first attempt failed, try with different control requests
            if (result < 0) {
                Log.d(TAG, "Trying alternative streaming command (PROBE)");
                result = usbConnection.controlTransfer(
                    0x21, // bmRequestType
                    0x01, // bRequest (SET_CUR)
                    0x0100, // wValue (VS_PROBE_CONTROL << 8) - try probe instead
                    targetInterface.getId(), // wIndex
                    data,
                    data.length,
                    5000
                );
                Log.d(TAG, "Alternative streaming command result: " + result);
            }
            
            // Also try sending to the video control interface as some cameras need it
            if (result < 0) {
                Log.d(TAG, "Trying streaming command on video control interface");
                UsbInterface videoControlInterface = usbDevice.getInterface(0); // Interface 0 is control
                if (videoControlInterface != null) {
                    result = usbConnection.controlTransfer(
                        0x21, // bmRequestType
                        0x01, // bRequest (SET_CUR)  
                        0x0200, // wValue (VS_COMMIT_CONTROL << 8)
                        1, // wIndex (video streaming interface number - standard is 1)
                        data,
                        data.length,
                        5000
                    );
                    Log.d(TAG, "Control interface streaming command result: " + result);
                }
            }
            
            return result >= 0;
            
        } catch (Exception e) {
            Log.e(TAG, "Error sending streaming command", e);
            return false;
        }
    }
    
    @ReactMethod
    public void checkSystemCameras(Promise promise) {
        try {
            CameraManager cameraManager = (CameraManager) getReactApplicationContext().getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) {
                promise.resolve("No camera manager available");
                return;
            }
            
            String[] cameraIds = cameraManager.getCameraIdList();
            WritableMap result = Arguments.createMap();
            result.putInt("totalCameras", cameraIds.length);
            
            for (int i = 0; i < cameraIds.length; i++) {
                String cameraId = cameraIds[i];
                CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(cameraId);
                
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                Integer supportLevel = characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
                
                WritableMap cameraInfo = Arguments.createMap();
                cameraInfo.putString("id", cameraId);
                cameraInfo.putInt("facing", facing != null ? facing : -1);
                cameraInfo.putInt("supportLevel", supportLevel != null ? supportLevel : -1);
                
                // Check if it's external
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                    cameraInfo.putBoolean("isExternal", true);
                    Log.d(TAG, "Found external camera: " + cameraId);
                } else {
                    cameraInfo.putBoolean("isExternal", false);
                }
                
                result.putMap("camera_" + i, cameraInfo);
            }
            
            promise.resolve(result);
            
        } catch (Exception e) {
            Log.e(TAG, "Error checking system cameras", e);
            promise.reject("CAMERA_CHECK_ERROR", e.getMessage());
        }
    }

    private boolean tryCamera2Approach() {
        try {
            Log.d(TAG, "Attempting Camera2 API approach for UVC camera");
            CameraManager cameraManager = (CameraManager) getReactApplicationContext().getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) {
                return false;
            }
            
            String[] cameraIds = cameraManager.getCameraIdList();
            for (String cameraId : cameraIds) {
                CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(cameraId);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                
                // Look for external cameras (likely UVC)
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                    Log.d(TAG, "Found external camera via Camera2: " + cameraId);
                    // For now, just log the success - full implementation would require camera session setup
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Camera2 approach failed", e);
            return false;
        }
    }
    
    private boolean processVideoFrame(byte[] buffer, int length) {
        try {
            // Process different video formats based on your camera's capabilities
            if (length > 10) {
                
                // Check for MJPEG format (starts with JPEG SOI marker 0xFF 0xD8)
                if ((buffer[0] & 0xFF) == 0xFF && (buffer[1] & 0xFF) == 0xD8) {
                    Log.d(TAG, "Found MJPEG SOI marker, frame length: " + length);
                    
                    // Look for JPEG EOI marker (0xFF 0xD9) to validate complete frame
                    boolean foundEOI = false;
                    int eoi_pos = -1;
                    for (int i = length - 10; i > 10; i--) {
                        if ((buffer[i] & 0xFF) == 0xFF && (buffer[i + 1] & 0xFF) == 0xD9) {
                            foundEOI = true;
                            eoi_pos = i + 2;
                            break;
                        }
                    }
                    
                    if (foundEOI) {
                        Log.d(TAG, "Complete MJPEG frame found, size: " + eoi_pos);
                        
                        // Validate frame size is reasonable for MJPEG
                        if (eoi_pos > 1000 && eoi_pos <= 2764800) { // Max for 1280x720 MJPEG
                            sendFrameToView(buffer, eoi_pos);
                            return true;
                        } else {
                            Log.w(TAG, "MJPEG frame size out of expected range: " + eoi_pos);
                        }
                    } else {
                        Log.d(TAG, "MJPEG frame incomplete - no EOI marker found");
                        // Still try to send partial frame for testing
                        if (length > 5000) {
                            sendFrameToView(buffer, length);
                            return true;
                        }
                    }
                }
                
                // Check for YUY2 uncompressed format (your camera's primary format)
                // Expected frame sizes for YUY2 (16 bits per pixel):
                // 640x480 = 614400 bytes
                // 640x360 = 460800 bytes  
                // 352x288 = 202752 bytes
                // 320x240 = 153600 bytes
                // 176x144 = 50688 bytes
                // 160x120 = 38400 bytes
                // 1280x720 = 1843200 bytes
                else if (length == 614400 || length == 460800 || length == 202752 || 
                         length == 153600 || length == 50688 || length == 38400 || 
                         length == 1843200) {
                    Log.d(TAG, "YUY2 frame detected, exact size match: " + length + " bytes");
                    sendFrameToView(buffer, length);
                    return true;
                }
                
                // Check for approximate YUY2 sizes (allowing some header/padding)
                else if ((length > 614000 && length < 615000) ||  // 640x480 range
                         (length > 460000 && length < 461000) ||  // 640x360 range
                         (length > 202000 && length < 203000) ||  // 352x288 range
                         (length > 153000 && length < 154000) ||  // 320x240 range
                         (length > 50000 && length < 51000) ||    // 176x144 range
                         (length > 38000 && length < 39000) ||    // 160x120 range
                         (length > 1840000 && length < 1845000)) { // 1280x720 range
                    Log.d(TAG, "Probable YUY2 frame (with headers), length: " + length);
                    sendFrameToView(buffer, length);
                    return true;
                }
                
                // Check for UVC payload header (common in UVC cameras)
                else if (length > 12 && (buffer[0] == 0x0C || buffer[0] == 0x02 || (buffer[0] & 0x0F) <= 12)) {
                    Log.d(TAG, "Found UVC payload header, processing payload");
                    
                    int headerLength = buffer[0] & 0x0F;
                    if (headerLength > 0 && headerLength < length) {
                        int dataStart = headerLength;
                        int payloadSize = length - dataStart;
                        
                        // Check if payload after header matches expected sizes
                        if (payloadSize == 614400 || payloadSize == 460800 || payloadSize == 153600 ||
                            (payloadSize > 612000 && payloadSize < 616000)) { // YUY2 with tolerance
                            
                            Log.d(TAG, "YUY2 data found after UVC header at offset " + dataStart + ", size: " + payloadSize);
                            
                            // Create new buffer without UVC header
                            byte[] frameData = new byte[payloadSize];
                            System.arraycopy(buffer, dataStart, frameData, 0, payloadSize);
                            
                            sendFrameToView(frameData, frameData.length);
                            return true;
                        }
                        
                        // Check for MJPEG after UVC header
                        else if (dataStart + 2 < length &&
                                (buffer[dataStart] & 0xFF) == 0xFF && 
                                (buffer[dataStart + 1] & 0xFF) == 0xD8) {
                            
                            Log.d(TAG, "MJPEG data found after UVC header at offset " + dataStart);
                            
                            // Create new buffer without UVC header
                            byte[] frameData = new byte[payloadSize];
                            System.arraycopy(buffer, dataStart, frameData, 0, payloadSize);
                            
                            sendFrameToView(frameData, frameData.length);
                            return true;
                        }
                    }
                }
                
                // Any significant data chunk that might be video (for debugging)
                else if (length > 50000) {
                    Log.d(TAG, "Large data chunk received: " + length + " bytes, trying to process");
                    
                    // Log first 16 bytes for debugging
                    StringBuilder hex = new StringBuilder();
                    for (int i = 0; i < Math.min(16, length); i++) {
                        hex.append(String.format("%02X ", buffer[i] & 0xFF));
                    }
                    Log.d(TAG, "Data starts with: " + hex.toString());
                    
                    sendFrameToView(buffer, length);
                    return true;
                }
            }
            
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Error processing video frame", e);
            return false;
        }
    }
    
    private void sendFrameToView(byte[] frameData, int length) {
        try {
            // For now, just log that we have frame data
            // TODO: Send to TextureView for rendering
            Log.d(TAG, "Sending frame to view, size: " + length);
            
            // Send event to React Native with frame info
            WritableMap frameInfo = Arguments.createMap();
            frameInfo.putInt("size", length);
            frameInfo.putString("type", "video_frame");
            sendEvent("onVideoFrame", frameInfo);
            
        } catch (Exception e) {
            Log.e(TAG, "Error sending frame to view", e);
        }
    }

    private void startOptimizedUvcCapture() {
        videoCaptureThread = new Thread(new Runnable() {
            @Override
            public void run() {
                Log.d(TAG, "Starting optimized UVC video capture");
                
                // Send UVC streaming start command
                if (!sendStreamingCommand(true)) {
                    Log.e(TAG, "Failed to start UVC streaming");
                    return;
                }
                
                // Wait for camera to initialize streaming
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    return;
                }
                
                // Configure for UVC streaming
                int packetSize = usbEndpoint.getMaxPacketSize();
                int bufferSize = Math.max(2048, packetSize * 16); // Larger buffer for video
                byte[] readBuffer = new byte[bufferSize];
                byte[] frameBuffer = new byte[bufferSize * 8]; // Frame accumulator
                int frameSize = 0;
                boolean inFrame = false;
                
                Log.d(TAG, "UVC capture configured: packetSize=" + packetSize + ", bufferSize=" + bufferSize);
                Log.d(TAG, "Endpoint: 0x" + Integer.toHexString(usbEndpoint.getAddress()));
                
                int frameCount = 0;
                long lastFrameTime = System.currentTimeMillis();
                
                while (isStreaming && !Thread.currentThread().isInterrupted()) {
                    try {
                        // Read from UVC camera with short timeout for responsiveness
                        int bytesRead = usbConnection.bulkTransfer(usbEndpoint, readBuffer, readBuffer.length, 30);
                        
                        if (bytesRead > 0) {
                            Log.v(TAG, "UVC read: " + bytesRead + " bytes");
                            
                            // Process video data for frame boundaries
                            for (int i = 0; i < bytesRead; i++) {
                                if (frameSize >= frameBuffer.length - 1) {
                                    Log.w(TAG, "Frame buffer full, resetting");
                                    frameSize = 0;
                                    inFrame = false;
                                    continue;
                                }
                                
                                frameBuffer[frameSize++] = readBuffer[i];
                                
                                // Check for MJPEG frame start (FF D8)
                                if (!inFrame && frameSize >= 2 && 
                                    (frameBuffer[frameSize-2] & 0xFF) == 0xFF && 
                                    (frameBuffer[frameSize-1] & 0xFF) == 0xD8) {
                                    Log.d(TAG, "MJPEG frame start detected");
                                    inFrame = true;
                                    frameSize = 2; // Reset to keep only SOI marker
                                    frameBuffer[0] = (byte)0xFF;
                                    frameBuffer[1] = (byte)0xD8;
                                }
                                
                                // Check for MJPEG frame end (FF D9)
                                if (inFrame && frameSize >= 2 && 
                                    (frameBuffer[frameSize-2] & 0xFF) == 0xFF && 
                                    (frameBuffer[frameSize-1] & 0xFF) == 0xD9) {
                                    
                                    frameCount++;
                                    long currentTime = System.currentTimeMillis();
                                    Log.d(TAG, "Complete MJPEG frame #" + frameCount + ": " + frameSize + " bytes" +
                                         " (fps: " + (1000.0 / Math.max(1, currentTime - lastFrameTime)) + ")");
                                    lastFrameTime = currentTime;
                                    
                                    // Send frame to React Native
                                    sendVideoFrameEvent(frameBuffer, frameSize);
                                    
                                    // Reset for next frame
                                    frameSize = 0;
                                    inFrame = false;
                                }
                            }
                            
                            // Also handle non-MJPEG data (raw YUV, etc.)
                            if (!inFrame && frameSize > 1024) {
                                frameCount++;
                                Log.d(TAG, "Raw frame #" + frameCount + ": " + frameSize + " bytes");
                                sendVideoFrameEvent(frameBuffer, frameSize);
                                frameSize = 0;
                            }
                            
                            errorCount = 0;
                            
                        } else if (bytesRead == 0) {
                            // No data available - normal for UVC
                            Thread.sleep(1);
                            
                        } else {
                            // Error reading
                            Log.w(TAG, "UVC read error: " + bytesRead);
                            errorCount++;
                            
                            if (errorCount > 200) {
                                Log.e(TAG, "Too many read errors, stopping UVC capture");
                                break;
                            }
                            Thread.sleep(5);
                        }
                        
                    } catch (InterruptedException e) {
                        Log.d(TAG, "UVC capture interrupted");
                        break;
                    } catch (Exception e) {
                        Log.e(TAG, "UVC capture error: " + e.getMessage());
                        errorCount++;
                        
                        if (errorCount > 100) {
                            Log.e(TAG, "Fatal UVC errors, stopping");
                            break;
                        }
                        
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ie) {
                            break;
                        }
                    }
                }
                
                // Stop UVC streaming
                sendStreamingCommand(false);
                Log.d(TAG, "Optimized UVC capture ended. Total frames: " + frameCount);
            }
        });
        
        videoCaptureThread.start();
    }
    
    private void sendVideoFrameEvent(byte[] frameData, int frameSize) {
        try {
            WritableMap frameInfo = Arguments.createMap();
            frameInfo.putInt("size", frameSize);
            frameInfo.putDouble("timestamp", System.currentTimeMillis());
            
            // Detect frame format
            String format = "RAW";
            if (frameSize >= 2 && (frameData[0] & 0xFF) == 0xFF && (frameData[1] & 0xFF) == 0xD8) {
                format = "MJPEG";
            }
            frameInfo.putString("format", format);
            
            // Send to React Native
            sendEvent("onVideoFrame", frameInfo);
            
            Log.v(TAG, "Sent " + format + " frame event: " + frameSize + " bytes");
            
        } catch (Exception e) {
            Log.e(TAG, "Error sending frame event", e);
        }
    }

    private void startMultiInterfaceCapture() {
        videoCaptureThread = new Thread(new Runnable() {
            @Override
            public void run() {
                Log.d(TAG, "Starting multi-interface UVC capture exploration");
                
                // First, let's analyze ALL interfaces in detail
                analyzeAllInterfaces();
                
                // Try each interface systematically
                for (int interfaceIndex = 0; interfaceIndex < usbDevice.getInterfaceCount(); interfaceIndex++) {
                    if (!isStreaming) break;
                    
                    UsbInterface testInterface = usbDevice.getInterface(interfaceIndex);
                    Log.d(TAG, "=== TESTING INTERFACE " + interfaceIndex + " ===");
                    
                    if (tryInterfaceForVideoData(testInterface, interfaceIndex)) {
                        Log.d(TAG, "SUCCESS: Interface " + interfaceIndex + " provided video data!");
                        return; // Success, use this interface
                    }
                    
                    // Small delay between interface tests
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                
                Log.e(TAG, "No interface provided usable video data");
            }
        });
        
        videoCaptureThread.start();
    }
    
    private void analyzeAllInterfaces() {
        Log.d(TAG, "=== COMPLETE INTERFACE ANALYSIS ===");
        Log.d(TAG, "Device: " + usbDevice.getProductName() + " (VID:" + usbDevice.getVendorId() + ", PID:" + usbDevice.getProductId() + ")");
        
        for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
            UsbInterface iface = usbDevice.getInterface(i);
            Log.d(TAG, "Interface " + i + ":");
            Log.d(TAG, "  Class: " + iface.getInterfaceClass() + " (USB class)");
            Log.d(TAG, "  Subclass: " + iface.getInterfaceSubclass());
            Log.d(TAG, "  Protocol: " + iface.getInterfaceProtocol());
            Log.d(TAG, "  ID: " + iface.getId());
            Log.d(TAG, "  Endpoints: " + iface.getEndpointCount());
            
            // Analyze each endpoint
            for (int j = 0; j < iface.getEndpointCount(); j++) {
                UsbEndpoint endpoint = iface.getEndpoint(j);
                String type = "";
                switch (endpoint.getType()) {
                    case UsbConstants.USB_ENDPOINT_XFER_CONTROL: type = "CONTROL"; break;
                    case UsbConstants.USB_ENDPOINT_XFER_ISOC: type = "ISOCHRONOUS"; break;
                    case UsbConstants.USB_ENDPOINT_XFER_BULK: type = "BULK"; break;
                    case UsbConstants.USB_ENDPOINT_XFER_INT: type = "INTERRUPT"; break;
                    default: type = "UNKNOWN"; break;
                }
                
                String direction = (endpoint.getDirection() == UsbConstants.USB_DIR_IN) ? "IN" : "OUT";
                
                Log.d(TAG, "    Endpoint " + j + ": " + type + " " + direction + 
                     " (addr: 0x" + Integer.toHexString(endpoint.getAddress()) + 
                     ", maxPacket: " + endpoint.getMaxPacketSize() + 
                     ", interval: " + endpoint.getInterval() + ")");
            }
            
            // Check alternate settings
            Log.d(TAG, "  Alternate settings: Checking...");
            try {
                for (int alt = 0; alt < 10; alt++) { // Check up to 10 alternate settings
                    if (usbConnection.setInterface(iface)) {
                        Log.d(TAG, "    Alt setting " + alt + ": Available");
                    } else {
                        break;
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "    Alt settings check failed: " + e.getMessage());
            }
        }
    }
    
    private boolean tryInterfaceForVideoData(UsbInterface testInterface, int interfaceIndex) {
        Log.d(TAG, "Testing interface " + interfaceIndex + " for video data...");
        Log.d(TAG, "  asdasdas: " + testInterface);
        Log.d(TAG, "  Endpoints: " + testInterface.getEndpointCount());
        if (testInterface.getEndpointCount() == 0) {
            Log.d(TAG, "Interface " + interfaceIndex + " has no endpoints, skipping");
            return false;
        }
        
        // Claim the interface
        if (!usbConnection.claimInterface(testInterface, true)) {
            Log.w(TAG, "Could not claim interface " + interfaceIndex);
            return false;
        }
        
        try {
            // Try each endpoint in this interface
            for (int endpointIndex = 0; endpointIndex < testInterface.getEndpointCount(); endpointIndex++) {
                UsbEndpoint endpoint = testInterface.getEndpoint(endpointIndex);
                
                // Only try input endpoints
                if (endpoint.getDirection() != UsbConstants.USB_DIR_IN) {
                    Log.d(TAG, "Endpoint " + endpointIndex + " is OUTPUT, skipping");
                    continue;
                }
                
                Log.d(TAG, "Testing endpoint " + endpointIndex + " in interface " + interfaceIndex);
                
                if (tryEndpointForVideoData(endpoint, interfaceIndex, endpointIndex)) {
                    Log.d(TAG, "SUCCESS: Found video data on interface " + interfaceIndex + ", endpoint " + endpointIndex);
                    return true;
                }
            }
            
        } finally {
            usbConnection.releaseInterface(testInterface);
        }
        
        return false;
    }
    
    private boolean tryEndpointForVideoData(UsbEndpoint endpoint, int interfaceIndex, int endpointIndex) {
        Log.d(TAG, "Testing endpoint - Type: " + endpoint.getType() + 
             ", Address: 0x" + Integer.toHexString(endpoint.getAddress()) + 
             ", MaxPacket: " + endpoint.getMaxPacketSize());
        
        // Try different buffer sizes
        int[] bufferSizes = {64, 256, 1024, 4096, endpoint.getMaxPacketSize(), endpoint.getMaxPacketSize() * 2};
        
        for (int bufferSize : bufferSizes) {
            if (bufferSize <= 0) continue;
            
            Log.d(TAG, "Trying buffer size: " + bufferSize);
            byte[] buffer = new byte[bufferSize];
            
            // Try multiple read attempts with different timeouts
            int[] timeouts = {1, 10, 50, 100, 500};
            
            for (int timeout : timeouts) {
                try {
                    int bytesRead = -1;
                    
                    // Try different transfer types
                    switch (endpoint.getType()) {
                        case UsbConstants.USB_ENDPOINT_XFER_BULK:
                            bytesRead = usbConnection.bulkTransfer(endpoint, buffer, buffer.length, timeout);
                            break;
                        case UsbConstants.USB_ENDPOINT_XFER_INT:
                            // For interrupt endpoints, try control transfer approach
                            bytesRead = usbConnection.bulkTransfer(endpoint, buffer, buffer.length, timeout);
                            break;
                        case UsbConstants.USB_ENDPOINT_XFER_ISOC:
                            // Isochronous - try bulk transfer as fallback
                            bytesRead = usbConnection.bulkTransfer(endpoint, buffer, buffer.length, timeout);
                            break;
                    }
                    
                    if (bytesRead > 0) {
                        Log.d(TAG, "SUCCESS: Read " + bytesRead + " bytes from interface " + interfaceIndex + 
                             ", endpoint " + endpointIndex + " (buffer: " + bufferSize + ", timeout: " + timeout + ")");
                        
                        // Analyze the data
                        analyzeVideoData(buffer, bytesRead, interfaceIndex, endpointIndex);
                        
                        // Start continuous capture from this endpoint
                        startContinuousCapture(endpoint, bufferSize, timeout);
                        return true;
                    } else if (bytesRead == 0) {
                        Log.v(TAG, "No data (timeout: " + timeout + "ms)");
                    } else {
                        Log.v(TAG, "Read error: " + bytesRead + " (timeout: " + timeout + "ms)");
                    }
                    
                } catch (Exception e) {
                    Log.v(TAG, "Transfer failed: " + e.getMessage());
                }
            }
        }
        
        return false;
    }
    
    private void analyzeVideoData(byte[] data, int length, int interfaceIndex, int endpointIndex) {
        Log.d(TAG, "=== VIDEO DATA ANALYSIS ===");
        Log.d(TAG, "Source: Interface " + interfaceIndex + ", Endpoint " + endpointIndex);
        Log.d(TAG, "Length: " + length + " bytes");
        
        // Show first 16 bytes as hex
        StringBuilder hex = new StringBuilder();
        StringBuilder ascii = new StringBuilder();
        int showBytes = Math.min(16, length);
        
        for (int i = 0; i < showBytes; i++) {
            hex.append(String.format("%02X ", data[i] & 0xFF));
            char c = (char)(data[i] & 0xFF);
            ascii.append((c >= 32 && c <= 126) ? c : '.');
        }
        
        Log.d(TAG, "Hex: " + hex.toString());
        Log.d(TAG, "ASCII: " + ascii.toString());
        
        // Check for common video formats
        if (length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) {
            Log.d(TAG, "FORMAT: MJPEG detected (starts with FF D8)");
        } else if (length >= 4) {
            Log.d(TAG, "FORMAT: Possibly raw YUV or other format");
        }
        
        // Send to React Native
        sendVideoFrameEvent(data, length);
    }
    
    private void startContinuousCapture(UsbEndpoint endpoint, int bufferSize, int timeout) {
        Log.d(TAG, "Starting continuous capture from working endpoint");
        
        byte[] buffer = new byte[bufferSize];
        int frameCount = 0;
        long startTime = System.currentTimeMillis();
        
        while (isStreaming && !Thread.currentThread().isInterrupted()) {
            try {
                int bytesRead = usbConnection.bulkTransfer(endpoint, buffer, buffer.length, timeout);
                
                if (bytesRead > 0) {
                    frameCount++;
                    long currentTime = System.currentTimeMillis();
                    double fps = frameCount / ((currentTime - startTime) / 1000.0);
                    
                    Log.v(TAG, "Frame " + frameCount + ": " + bytesRead + " bytes (fps: " + String.format("%.1f", fps) + ")");
                    
                    // Send to React Native
                    sendVideoFrameEvent(buffer, bytesRead);
                    
                    errorCount = 0;
                } else if (bytesRead == 0) {
                    // No data
                    Thread.sleep(1);
                } else {
                    // Error
                    errorCount++;
                    if (errorCount > 100) {
                        Log.e(TAG, "Too many errors, stopping continuous capture");
                        break;
                    }
                    Thread.sleep(10);
                }
                
            } catch (InterruptedException e) {
                Log.d(TAG, "Continuous capture interrupted");
                break;
            } catch (Exception e) {
                Log.e(TAG, "Continuous capture error: " + e.getMessage());
                errorCount++;
                if (errorCount > 50) break;
                
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
        
        Log.d(TAG, "Continuous capture ended. Total frames: " + frameCount);
    }
    
    private boolean startYuy2OptimizedCapture() {
        try {
            Log.d(TAG, "Starting YUY2 optimized capture for OTG camera");
            
            if (usbEndpoint == null) {
                Log.e(TAG, "No endpoint available for YUY2 capture");
                return false;
            }
            
            // Send streaming start command
            if (!sendStreamingCommand(true)) {
                Log.w(TAG, "Streaming command failed, trying without it");
            } else {
                Log.d(TAG, "Streaming command sent successfully");
                Thread.sleep(200); // Give camera time to start
            }
            
            videoCaptureThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    Log.d(TAG, "YUY2 capture thread started");
                    
                    // Expected YUY2 frame sizes for your camera
                    final int[] expectedSizes = {614400, 460800, 202752, 153600, 50688, 38400, 1843200};
                    
                    // Use endpoint-specific buffer sizing
                    int packetSize = usbEndpoint.getMaxPacketSize();
                    int bufferSize = Math.max(packetSize * 32, 65536); // Large buffer for YUY2
                    byte[] readBuffer = new byte[bufferSize];
                    byte[] frameBuffer = new byte[1843200]; // Max frame size (1280x720 YUY2)
                    int frameSize = 0;
                    
                    Log.d(TAG, "YUY2 capture configured: packetSize=" + packetSize + ", bufferSize=" + bufferSize);
                    Log.d(TAG, "Target endpoint: 0x" + Integer.toHexString(usbEndpoint.getAddress()));
                    
                    int frameCount = 0;
                    long lastFrameTime = System.currentTimeMillis();
                    long lastLogTime = System.currentTimeMillis();
                    int totalBytesRead = 0;
                    
                    while (isStreaming && !Thread.currentThread().isInterrupted()) {
                        try {
                            // Read from UVC camera
                            int bytesRead = usbConnection.bulkTransfer(usbEndpoint, readBuffer, readBuffer.length, 50);
                            
                            if (bytesRead > 0) {
                                totalBytesRead += bytesRead;
                                
                                // Reset error count on successful read
                                errorCount = 0;
                                
                                // Log first few successful reads
                                if (frameCount < 5) {
                                    Log.d(TAG, "SUCCESS: Read " + bytesRead + " bytes from endpoint 0x" + 
                                         Integer.toHexString(usbEndpoint.getAddress()));
                                }
                                
                                // Accumulate data into frame buffer
                                if (frameSize + bytesRead <= frameBuffer.length) {
                                    System.arraycopy(readBuffer, 0, frameBuffer, frameSize, bytesRead);
                                    frameSize += bytesRead;
                                    
                                    // Check if we have a complete frame
                                    boolean isCompleteFrame = false;
                                    for (int expectedSize : expectedSizes) {
                                        if (frameSize == expectedSize) {
                                            isCompleteFrame = true;
                                            break;
                                        }
                                    }
                                    
                                    // Also check for frames with UVC headers
                                    if (!isCompleteFrame && frameSize > 12) {
                                        // Remove potential UVC header and check size
                                        for (int headerSize = 2; headerSize <= 12; headerSize++) {
                                            int payloadSize = frameSize - headerSize;
                                            for (int expectedSize : expectedSizes) {
                                                if (payloadSize == expectedSize) {
                                                    // Found complete frame with header
                                                    isCompleteFrame = true;
                                                    
                                                    // Create frame without header
                                                    byte[] cleanFrame = new byte[payloadSize];
                                                    System.arraycopy(frameBuffer, headerSize, cleanFrame, 0, payloadSize);
                                                    
                                                    frameCount++;
                                                    long currentTime = System.currentTimeMillis();
                                                    
                                                    Log.d(TAG, "YUY2 frame #" + frameCount + ": " + payloadSize + " bytes" +
                                                         " (fps: " + String.format("%.1f", 1000.0 / Math.max(1, currentTime - lastFrameTime)) + ")");
                                                    lastFrameTime = currentTime;
                                                    
                                                    sendVideoFrameEvent(cleanFrame, payloadSize);
                                                    frameSize = 0; // Reset for next frame
                                                    break;
                                                }
                                            }
                                            if (isCompleteFrame) break;
                                        }
                                    }
                                    
                                    // Handle complete frame without header
                                    if (isCompleteFrame && frameSize > 0) {
                                        frameCount++;
                                        long currentTime = System.currentTimeMillis();
                                        
                                        Log.d(TAG, "YUY2 frame #" + frameCount + ": " + frameSize + " bytes" +
                                             " (fps: " + String.format("%.1f", 1000.0 / Math.max(1, currentTime - lastFrameTime)) + ")");
                                        lastFrameTime = currentTime;
                                        
                                        sendVideoFrameEvent(frameBuffer, frameSize);
                                        frameSize = 0; // Reset for next frame
                                    }
                                    
                                    // Prevent buffer overflow
                                    if (frameSize > frameBuffer.length * 0.9) {
                                        Log.w(TAG, "Frame buffer near full (" + frameSize + "), resetting");
                                        frameSize = 0;
                                    }
                                    
                                } else {
                                    Log.w(TAG, "Frame buffer overflow, resetting");
                                    frameSize = 0;
                                }
                                
                                errorCount = 0;
                                
                                // Periodic logging
                                long currentTime = System.currentTimeMillis();
                                if (currentTime - lastLogTime > 5000) {
                                    double dataRate = (totalBytesRead / 1024.0) / ((currentTime - lastLogTime) / 1000.0);
                                    Log.d(TAG, "YUY2 capture stats: " + frameCount + " frames, " + 
                                         String.format("%.1f", dataRate) + " KB/s");
                                    lastLogTime = currentTime;
                                    totalBytesRead = 0;
                                }
                                
                            } else if (bytesRead == 0) {
                                // No data available
                                Thread.sleep(1);
                                
                            } else {
                                // Error reading - log the specific error
                                errorCount++;
                                if (errorCount <= 10 || errorCount % 100 == 0) {
                                    Log.w(TAG, "USB read error " + errorCount + ": bytesRead=" + bytesRead + 
                                         " (endpoint=0x" + Integer.toHexString(usbEndpoint.getAddress()) + 
                                         ", interface=" + actualInterfaceId + ")");
                                }
                                
                                if (errorCount > 500) {
                                    Log.e(TAG, "Too many YUY2 read errors, stopping");
                                    Log.e(TAG, "Final error analysis:");
                                    Log.e(TAG, "  - Endpoint: 0x" + Integer.toHexString(usbEndpoint.getAddress()));
                                    Log.e(TAG, "  - Interface: " + actualInterfaceId);
                                    Log.e(TAG, "  - Max packet size: " + usbEndpoint.getMaxPacketSize());
                                    Log.e(TAG, "  - Buffer size: " + readBuffer.length);
                                    Log.e(TAG, "  - Connection valid: " + (usbConnection != null));
                                    Log.e(TAG, "  - Interface claimed: " + (usbInterface != null));
                                    break;
                                }
                                Thread.sleep(5);
                            }
                            
                        } catch (InterruptedException e) {
                            Log.d(TAG, "YUY2 capture interrupted");
                            break;
                        } catch (Exception e) {
                            Log.e(TAG, "YUY2 capture error: " + e.getMessage());
                            errorCount++;
                            
                            if (errorCount > 100) {
                                Log.e(TAG, "Fatal YUY2 errors, stopping");
                                break;
                            }
                            
                            try {
                                Thread.sleep(100);
                            } catch (InterruptedException ie) {
                                break;
                            }
                        }
                    }
                    
                    Log.d(TAG, "YUY2 capture ended. Total frames: " + frameCount);
                }
            });
            
            videoCaptureThread.start();
            return true;
            
        } catch (Exception e) {
            Log.e(TAG, "Error starting YUY2 capture", e);
            return false;
        }
    }
    
    private boolean tryAlternateSettings() {
        try {
            Log.d(TAG, "Trying alternate settings for video streaming interface");
            
            // UVC cameras often need alternate setting > 0 to activate video endpoints
            for (int altSetting = 1; altSetting <= 8; altSetting++) {
                try {
                    Log.d(TAG, "Trying alternate setting " + altSetting);
                    
                    // Try to set alternate interface
                    int result = usbConnection.controlTransfer(
                        0x01, // bmRequestType (Standard, Interface, Host to Device)
                        0x0B, // bRequest (SET_INTERFACE)
                        altSetting, // wValue (alternate setting)
                        actualInterfaceId >= 0 ? actualInterfaceId : usbInterface.getId(), // wIndex - use correct interface
                        null, // no data
                        0, // data length
                        1000 // timeout
                    );
                    
                    if (result >= 0) {
                        Log.d(TAG, "Successfully set alternate setting " + altSetting);
                        
                        // Small delay for interface to configure
                        Thread.sleep(100);
                        
                        // Re-claim interface after setting alternate
                        usbConnection.releaseInterface(usbInterface);
                        if (usbConnection.claimInterface(usbInterface, true)) {
                            
                            // IMPORTANT: Get a fresh interface reference to see the new endpoints
                            UsbInterface freshInterface = usbDevice.getInterface(actualInterfaceId >= 0 ? actualInterfaceId : usbInterface.getId());
                            int endpointCount = freshInterface.getEndpointCount();
                            
                            Log.d(TAG, "Alt setting " + altSetting + " now has " + endpointCount + " endpoints");
                            
                            // Check each endpoint in the fresh interface
                            for (int i = 0; i < endpointCount; i++) {
                                UsbEndpoint ep = freshInterface.getEndpoint(i);
                                Log.d(TAG, "Alt " + altSetting + " endpoint " + i + ": type=" + ep.getType() + 
                                     ", direction=" + ep.getDirection() + ", addr=0x" + Integer.toHexString(ep.getAddress()) +
                                     ", size=" + ep.getMaxPacketSize());
                                
                                // Look for our target endpoint 130 (0x82)
                                if ((ep.getAddress() == 130 || ep.getAddress() == 0x82) && 
                                    ep.getDirection() == UsbConstants.USB_DIR_IN && 
                                    ep.getMaxPacketSize() > 0) {
                                    usbEndpoint = ep;
                                    usbInterface = freshInterface; // Update to fresh interface
                                    Log.d(TAG, "Found target endpoint 130 in alternate setting " + altSetting);
                                    return true;
                                }
                                
                                // Also accept any IN endpoint with reasonable size as backup
                                if (usbEndpoint == null && 
                                    ep.getDirection() == UsbConstants.USB_DIR_IN && 
                                    ep.getMaxPacketSize() > 512) {
                                    usbEndpoint = ep;
                                    usbInterface = freshInterface; // Update to fresh interface
                                    Log.d(TAG, "Found backup endpoint in alternate setting " + altSetting + 
                                         ": addr=0x" + Integer.toHexString(ep.getAddress()) + ", size=" + ep.getMaxPacketSize());
                                }
                            }
                            
                            // Return true if we found any endpoints in this alternate setting
                            if (endpointCount > 0) {
                                Log.d(TAG, "Alternate setting " + altSetting + " activated with " + endpointCount + " endpoints");
                                return true;
                            }
                        } else {
                            Log.w(TAG, "Could not re-claim interface after setting alternate " + altSetting);
                        }
                    } else {
                        Log.d(TAG, "Failed to set alternate setting " + altSetting + ", result: " + result);
                    }
                    
                } catch (Exception e) {
                    Log.d(TAG, "Error with alternate setting " + altSetting + ": " + e.getMessage());
                }
            }
            
            Log.d(TAG, "No suitable alternate settings found on Interface 1, checking if Interface 2 is better");
            return false;
            
        } catch (Exception e) {
            Log.e(TAG, "Error trying alternate settings", e);
            return false;
        }
    }
}
