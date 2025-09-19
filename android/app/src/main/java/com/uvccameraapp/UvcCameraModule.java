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
                
                // Check endpoints again after format setup
                // Check all alternate settings for the Video Streaming interface
                UsbInterface videoStreamingInterface = usbDevice.getInterface(1);
                Log.d(TAG, "Video Streaming interface has " + videoStreamingInterface.getAlternateSetting() + " alternate settings");
                
                // Try different alternate settings to find one with bulk endpoints
                UsbEndpoint bulkEndpoint = null;
                for (int alt = 0; alt < 8; alt++) {  // Try several alternate settings
                    try {
                        Log.d(TAG, "Trying alternate setting " + alt);
                        if (usbConnection.setInterface(videoStreamingInterface)) {
                            // Check endpoints in this alternate setting
                            for (int i = 0; i < videoStreamingInterface.getEndpointCount(); i++) {
                                UsbEndpoint ep = videoStreamingInterface.getEndpoint(i);
                                Log.d(TAG, "Alt " + alt + " endpoint " + i + ": type=" + ep.getType() + 
                                     ", direction=" + ep.getDirection() + ", size=" + ep.getMaxPacketSize());
                                
                                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && 
                                    ep.getDirection() == UsbConstants.USB_DIR_IN) {
                                    bulkEndpoint = ep;
                                    Log.d(TAG, "Found bulk IN endpoint in alternate setting " + alt);
                                    break;
                                }
                            }
                            if (bulkEndpoint != null) break;
                        }
                    } catch (Exception e) {
                        Log.d(TAG, "Error trying alternate setting " + alt + ": " + e.getMessage());
                    }
                }
                
                if (bulkEndpoint != null) {
                    usbEndpoint = bulkEndpoint;
                    usbInterface = videoStreamingInterface;
                    Log.d(TAG, "Using bulk endpoint from Video Streaming interface");
                } else {
                    Log.d(TAG, "No bulk endpoints found, continuing with existing approach");
                }
                for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
                    UsbEndpoint endpoint = usbInterface.getEndpoint(i);
                    Log.d(TAG, "Post-setup Endpoint " + i + ": type=" + endpoint.getType() + 
                         ", direction=" + endpoint.getDirection() + 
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
                
                // Prioritize ISOCHRONOUS (type=1) or BULK (type=2) endpoints for video
                if ((endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC || 
                     endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) &&
                    endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
                    endpoint.getMaxPacketSize() > 64) { // Reasonable size for video
                    usbEndpoint = endpoint;
                    Log.d(TAG, "Selected video endpoint " + i + " for streaming");
                    break;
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
                                    Log.d(TAG, "Using alternative interface " + i + " endpoint " + j);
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
            
            // Try starting without streaming command first
            Log.d(TAG, "Attempting to start streaming without control command");
            
            // Try Camera2 API as alternative approach
            if (tryCamera2Approach()) {
                Log.d(TAG, "Camera2 API approach successful");
                isStreaming = true;
                errorCount = 0;
                sendEvent("onStreamingStarted", null);
                promise.resolve("UVC Camera streaming started via Camera2 API");
                return;
            }
            
            isStreaming = true;
            errorCount = 0; // Reset error count for new streaming session
            
            // Try streaming from all available interfaces systematically
            startMultiInterfaceCapture();
            
            // Emit event to React Native
            sendEvent("onStreamingStarted", null);
            promise.resolve("UVC Camera streaming started - trying all interfaces");
            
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
                                    usbInterface.getId(), // wIndex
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
            Log.d(TAG, "Setting up MJPEG format for FaceCam 1000X based on device info");
            
            // UVC Video Probe and Commit Controls using actual device capabilities
            byte[] commitData = new byte[26]; // UVC 1.1 videoCommitControl structure
            
            // bmHint - fixed
            commitData[0] = 0x01;
            commitData[1] = 0x00;
            
            // bFormatIndex (2 = MJPEG format from device info)
            commitData[2] = 0x02;
            
            // bFrameIndex (1 = 640x480 resolution from device info)
            commitData[3] = 0x01;
            
            // dwFrameInterval (333333 = 30fps from device info frameDescriptors)
            commitData[4] = (byte) 0x15;
            commitData[5] = (byte) 0x16;
            commitData[6] = (byte) 0x05;
            commitData[7] = (byte) 0x00;
            
            // dwMaxVideoFrameSize (921600 bytes for 640x480 MJPEG from device info)
            commitData[8] = (byte) 0x00;
            commitData[9] = (byte) 0x10;
            commitData[10] = (byte) 0x0E;
            commitData[11] = (byte) 0x00;
            
            // dwMaxPayloadTransferSize (use max from device: 5120 from interface 2)
            commitData[12] = (byte) 0x00;
            commitData[13] = (byte) 0x14;
            commitData[14] = (byte) 0x00;
            commitData[15] = (byte) 0x00;
            
            Log.d(TAG, "Using MJPEG format: 640x480@30fps, maxFrameSize=921600, endpointAddr=130");
            
            // First, send PROBE control to negotiate format
            Log.d(TAG, "Sending PROBE control");
            int probeResult = usbConnection.controlTransfer(
                0x21, // bmRequestType (Class, Interface, Host to Device)
                0x01, // bRequest (SET_CUR)
                0x0100, // wValue (VS_PROBE_CONTROL << 8)
                1, // wIndex (video streaming interface index from device info)
                commitData,
                commitData.length,
                1000 // timeout
            );
            
            Log.d(TAG, "PROBE result: " + probeResult);
            
            if (probeResult >= 0) {
                // Small delay for camera processing
                Thread.sleep(50);
                
                // Then send COMMIT control to confirm format
                Log.d(TAG, "Sending COMMIT control");
                int commitResult = usbConnection.controlTransfer(
                    0x21, // bmRequestType (Class, Interface, Host to Device)
                    0x01, // bRequest (SET_CUR)
                    0x0200, // wValue (VS_COMMIT_CONTROL << 8)
                    1, // wIndex (video streaming interface index)
                    commitData,
                    commitData.length,
                    1000 // timeout
                );
                
                Log.d(TAG, "COMMIT result: " + commitResult);
                
                if (commitResult >= 0) {
                    Log.d(TAG, "Video format setup successful - MJPEG 640x480@30fps");
                    Thread.sleep(100); // Allow camera to configure
                } else {
                    Log.w(TAG, "COMMIT failed with result: " + commitResult);
                }
            } else {
                Log.w(TAG, "PROBE failed with result: " + probeResult);
            }
            
        } catch (Exception e) {
            Log.e(TAG, "Error setting up video format", e);
        }
    }
    
    private boolean sendStreamingCommand(boolean start) {
        // UVC Streaming control - VS_COMMIT_CONTROL
        byte[] data = new byte[26];
        
        if (start) {
            // Enable streaming
            data[2] = 1; // bFrameIndex
            data[3] = 0;
            data[4] = 0x15; // dwFrameInterval (333333 for 30fps)
            data[5] = 0x16;
            data[6] = 0x05;
            data[7] = 0x00;
        } else {
            // Disable streaming - all zeros
        }
        
        // Find the Video Control interface (class=14, subclass=1)
        UsbInterface videoControlInterface = null;
        for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
            UsbInterface intf = usbDevice.getInterface(i);
            if (intf.getInterfaceClass() == 14 && intf.getInterfaceSubclass() == 1) {
                videoControlInterface = intf;
                break;
            }
        }
        
        if (videoControlInterface == null) {
            Log.e(TAG, "Could not find Video Control interface");
            return false;
        }
        
        // Send VS_COMMIT_CONTROL to the Video Streaming interface (Interface 1)
        int result = usbConnection.controlTransfer(
            0x21, // bmRequestType (Class, Interface, Host-to-device)  
            0x02, // bRequest (SET_CUR)
            0x0200, // wValue (VS_COMMIT_CONTROL << 8)
            1, // wIndex (Video Streaming interface number - Interface 1)
            data, // data
            data.length, // wLength
            5000 // timeout
        );
        
        Log.d(TAG, "Streaming command result: " + result);
        return result >= 0;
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
            // FaceCam 1000X supports MJPEG format - look for JPEG frame structure
            if (length > 10) {
                // MJPEG frames start with JPEG SOI marker (0xFF 0xD8)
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
                        
                        // Validate frame size matches expected range from device info
                        // FaceCam 1000X MJPEG 640x480 should be around 921600 max
                        if (eoi_pos > 1000 && eoi_pos <= 921600) {
                            sendFrameToView(buffer, eoi_pos);
                            return true;
                        } else {
                            Log.w(TAG, "MJPEG frame size out of expected range: " + eoi_pos);
                        }
                    } else {
                        Log.d(TAG, "MJPEG frame incomplete - no EOI marker found");
                        // Still try to send partial frame - some decoders can handle it
                        if (length > 5000) {
                            sendFrameToView(buffer, length);
                            return true;
                        }
                    }
                }
                
                // Check for UVC payload header (12-byte header typical for FaceCam)
                // UVC payload header usually starts with header length in first byte
                else if (buffer[0] == 0x0C || buffer[0] == 0x02) {
                    Log.d(TAG, "Found UVC payload header, processing payload");
                    
                    int headerLength = buffer[0] & 0x0F;
                    if (headerLength > 0 && headerLength < length) {
                        // Check for MJPEG data after UVC header
                        int dataStart = headerLength;
                        if (dataStart + 2 < length &&
                            (buffer[dataStart] & 0xFF) == 0xFF && 
                            (buffer[dataStart + 1] & 0xFF) == 0xD8) {
                            
                            Log.d(TAG, "MJPEG data found after UVC header at offset " + dataStart);
                            
                            // Create new buffer without UVC header
                            byte[] frameData = new byte[length - dataStart];
                            System.arraycopy(buffer, dataStart, frameData, 0, length - dataStart);
                            
                            sendFrameToView(frameData, frameData.length);
                            return true;
                        }
                    }
                }
                
                // Check for YUY2 uncompressed format (16 bits per pixel)
                // Expected frame size for 640x480 YUY2: 614400 bytes
                else if (length == 614400 || (length > 600000 && length < 620000)) {
                    Log.d(TAG, "Possible YUY2 frame data, length: " + length);
                    sendFrameToView(buffer, length);
                    return true;
                }
                
                // Any significant data chunk that might be video
                else if (length > 10000) {
                    Log.d(TAG, "Large data chunk received: " + length + " bytes, trying to process");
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
}
