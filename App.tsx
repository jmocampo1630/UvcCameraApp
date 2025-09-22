/**
 * Sample React Native App
 * https://github.com/facebook/react-native
 *
 * @format
 */

import React, { useState, useEffect } from 'react';
import { Button, StatusBar, StyleSheet, Text, useColorScheme, View, Alert, ScrollView, TouchableOpacity } from 'react-native';
import {
  SafeAreaProvider,
} from 'react-native-safe-area-context';
import UvcCameraManager from './src/UvcCameraManager';
import UvcCameraView from './src/UvcCameraView';

function App() {
  const isDarkMode = useColorScheme() === 'dark';

  return (
    <SafeAreaProvider>
      <StatusBar barStyle={isDarkMode ? 'light-content' : 'dark-content'} />
      <AppContent />
    </SafeAreaProvider>
  );
}

function AppContent() {
  const [streaming, setStreaming] = useState(false);
  const [uvcDevices, setUvcDevices] = useState<any[]>([]);
  const [selectedDevice, setSelectedDevice] = useState<any>(null);
  const [permissionGranted, setPermissionGranted] = useState(false);
  const [frameCount, setFrameCount] = useState(0);
  const [lastFrameTime, setLastFrameTime] = useState<string>('');

  useEffect(() => {
    // Check for UVC devices on mount
    loadUvcDevices();
    
    // Set up event listeners
    const permissionListener = UvcCameraManager.addListener('onUsbPermissionGranted', () => {
      setPermissionGranted(true);
      Alert.alert('Success', 'USB permission granted! You can now start streaming.');
    });

    const deniedListener = UvcCameraManager.addListener('onUsbPermissionDenied', () => {
      Alert.alert('Error', 'USB permission denied. Cannot access camera.');
    });

    const streamStartListener = UvcCameraManager.addListener('onStreamingStarted', () => {
      setStreaming(true);
    });

    const streamStopListener = UvcCameraManager.addListener('onStreamingStopped', () => {
      setStreaming(false);
    });

    const videoFrameListener = UvcCameraManager.addListener('onVideoFrame', (frameInfo: any) => {
      console.log('📹 UVC Video frame received:', {
        size: frameInfo.size,
        format: frameInfo.format,
        timestamp: new Date(frameInfo.timestamp).toLocaleTimeString()
      });
      
      // Update UI to show video activity
      if (frameInfo.size > 0) {
        setFrameCount(prev => prev + 1);
        setLastFrameTime(new Date(frameInfo.timestamp).toLocaleTimeString());
      }
    });

    return () => {
      permissionListener?.remove();
      deniedListener?.remove();
      streamStartListener?.remove();
      streamStopListener?.remove();
      videoFrameListener?.remove();
    };
  }, []);

  const loadUvcDevices = async () => {
    try {
      console.log('Loading UVC devices...');
      const result = await UvcCameraManager.checkUsbDevices();
      console.log('UVC devices result:', result);
      
      // Update permission state from result
      if (result && result.hasPermission !== undefined) {
        setPermissionGranted(result.hasPermission);
        console.log('Permission status updated:', result.hasPermission);
      }
      
      // Handle both single device and array formats
      let devices = [];
      if (result && result.uvcDevice) {
        // Single device format
        devices = [result.uvcDevice];
      } else if (result && result.uvcDevices && result.uvcDevices.length > 0) {
        // Array format
        devices = result.uvcDevices;
      }
      console.log('UVC devices found:', devices);
      
      
      if (devices.length > 0) {
        setUvcDevices(devices);
        // Auto-select first device
        setSelectedDevice(devices[0]);
        console.log('UVC device found and selected:', devices[0]);
      } else {
        setUvcDevices([]);
        setSelectedDevice(null);
        console.log('No UVC devices found');
      }
      
    } catch (error) {
      console.error('Error loading UVC devices:', error);
      setUvcDevices([]);
      setSelectedDevice(null);
    }
  };

  const selectDevice = (device: any) => {
    setSelectedDevice(device);
    setStreaming(false); // Stop current streaming when switching devices
    setFrameCount(0); // Reset frame counter
    setLastFrameTime('');
  };

  const checkForUvcDevices = async () => {
    try {
      console.log('Checking for UVC devices...');
      await loadUvcDevices();
      Alert.alert('Devices Loaded', `Found ${uvcDevices.length} UVC devices. Permission: ${permissionGranted ? 'Granted' : 'Not granted'}`);
    } catch (error) {
      console.error('Error checking for UVC devices:', error);
      Alert.alert('Error', 'Failed to check for UVC devices');
    }
  };

  const requestUsbPermission = async () => {
    try {
      await UvcCameraManager.requestPermission();
    } catch (error) {
      console.error('Error requesting permission:', error);
      Alert.alert('Error', 'Failed to request USB permission');
    }
  };

  const toggleStreaming = async () => {
    try {
      if (!selectedDevice) {
        Alert.alert('No UVC Camera Selected', 'Please select a UVC camera first');
        return;
      }

      if (!permissionGranted) {
        await requestUsbPermission();
        return;
      }

      if (streaming) {
        await UvcCameraManager.stopStreaming();
      } else {
        await UvcCameraManager.startStreaming();
      }
    } catch (error) {
      console.error('Error toggling stream:', error);
      Alert.alert('Error', `Failed to ${streaming ? 'stop' : 'start'} streaming`);
    }
  };

  return (
    <View style={styles.container}>
      <Text style={styles.title}>UVC Camera App</Text>
      
      {/* UVC Device Selection */}
      <View style={styles.cameraSelection}>
        <Text style={styles.sectionTitle}>Select UVC Camera:</Text>
        <ScrollView style={styles.cameraList} showsVerticalScrollIndicator={false}>
          {uvcDevices.map((device, index) => (
            <TouchableOpacity
              key={index}
              style={[
                styles.cameraItem,
                selectedDevice?.productName === device.productName && styles.selectedCameraItem
              ]}
              onPress={() => selectDevice(device)}
            >
              <Text style={[
                styles.cameraItemText,
                selectedDevice?.productName === device.productName && styles.selectedCameraItemText
              ]}>
                {device.productName || `UVC Camera ${index + 1}`}
              </Text>
              <Text style={styles.cameraItemSubText}>
                VID: {device.vendorId}, PID: {device.productId}
              </Text>
            </TouchableOpacity>
          ))}
          {uvcDevices.length === 0 && (
            <Text style={styles.noCamerasText}>No UVC cameras found. Connect a USB camera via OTG and refresh.</Text>
          )}
        </ScrollView>
      </View>

      {/* Camera Preview */}
      <View style={styles.cameraContainer}>
        {streaming ? (
          <UvcCameraView 
            style={styles.camera}
            enabled={true}
            onSurfaceReady={(event) => console.log('Camera surface ready:', event.nativeEvent)}
            onSurfaceChanged={(event) => console.log('Camera surface changed:', event.nativeEvent)}
            onSurfaceDestroyed={() => console.log('Camera surface destroyed')}
          />
        ) : (
          <Text style={styles.info}>
            {!selectedDevice 
              ? 'No UVC camera selected\nSelect a UVC camera above to continue'
              : !permissionGranted
              ? `Selected: ${selectedDevice.productName || 'UVC Camera'}\nTap "Start" to request USB permission`
              : `Ready to stream: ${selectedDevice.productName || 'UVC Camera'}\nTap "Start" to begin`}
          </Text>
        )}
      </View>

      {/* Control Buttons */}
      <View style={styles.buttonContainer}>
        <Button
          title="Refresh UVC Devices"
          onPress={checkForUvcDevices}
          color="#2196F3"
        />
        <Button
          title={streaming ? 'Stop' : 'Start'}
          onPress={toggleStreaming}
          disabled={!selectedDevice}
          color={streaming ? "#F44336" : "#4CAF50"}
        />
      </View>
      
      {/* Status Info */}
      <Text style={styles.debugText}>
        UVC Camera: {selectedDevice ? (selectedDevice.productName || 'Connected') : 'None'} | Permission: {permissionGranted ? 'Yes' : 'No'}
      </Text>
      {streaming && (
        <Text style={styles.videoStatus}>
          📹 Frames: {frameCount} | Last: {lastFrameTime || 'None'}
        </Text>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    justifyContent: 'center',
    alignItems: 'center',
    backgroundColor: '#fff',
    padding: 20,
  },
  title: {
    fontSize: 20,
    marginBottom: 20,
    fontWeight: 'bold',
  },
  cameraSelection: {
    width: '100%',
    maxHeight: 150,
    marginBottom: 20,
  },
  sectionTitle: {
    fontSize: 16,
    fontWeight: 'bold',
    marginBottom: 10,
    color: '#333',
  },
  cameraList: {
    maxHeight: 120,
  },
  cameraItem: {
    padding: 12,
    marginVertical: 4,
    backgroundColor: '#f5f5f5',
    borderRadius: 8,
    borderWidth: 1,
    borderColor: '#ddd',
  },
  selectedCameraItem: {
    backgroundColor: '#e3f2fd',
    borderColor: '#2196F3',
    borderWidth: 2,
  },
  cameraItemText: {
    fontSize: 14,
    fontWeight: '500',
    color: '#333',
  },
  selectedCameraItemText: {
    color: '#1976d2',
    fontWeight: 'bold',
  },
  cameraItemSubText: {
    fontSize: 12,
    color: '#666',
    marginTop: 2,
  },
  noCamerasText: {
    textAlign: 'center',
    color: '#999',
    fontStyle: 'italic',
    padding: 20,
  },
  cameraContainer: {
    width: '100%',
    height: 250,
    marginBottom: 20,
    justifyContent: 'center',
    alignItems: 'center',
    backgroundColor: '#eee',
    borderRadius: 10,
  },
  camera: {
    width: '100%',
    height: '100%',
  },
  info: {
    color: '#888',
    textAlign: 'center',
    padding: 20,
  },
  buttonContainer: {
    flexDirection: 'row',
    gap: 15,
    marginBottom: 15,
  },
  debugText: {
    fontSize: 12,
    color: '#666',
    textAlign: 'center',
    marginTop: 10,
  },
  videoStatus: {
    fontSize: 11,
    color: '#4CAF50',
    textAlign: 'center',
    marginTop: 5,
    fontFamily: 'monospace',
  },
});

export default App;
