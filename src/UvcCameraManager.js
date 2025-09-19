import { NativeModules, NativeEventEmitter } from 'react-native';

const { UvcCameraModule } = NativeModules;

class UvcCameraManager {
  constructor() {
    this.eventEmitter = new NativeEventEmitter(UvcCameraModule);
    this.listeners = {};
  }

  // Check for connected UVC devices
  async checkUsbDevices() {
    try {
      return await UvcCameraModule.checkUsbDevices();
    } catch (error) {
      console.error('Error checking USB devices:', error);
      throw error;
    }
  }

  // Request permission to access USB device
  async requestPermission() {
    try {
      return await UvcCameraModule.requestPermission();
    } catch (error) {
      console.error('Error requesting USB permission:', error);
      throw error;
    }
  }

  // Start camera streaming
  async startStreaming() {
    try {
      return await UvcCameraModule.startStreaming();
    } catch (error) {
      console.error('Error starting camera stream:', error);
      throw error;
    }
  }

  // Stop camera streaming
  async stopStreaming() {
    try {
      return await UvcCameraModule.stopStreaming();
    } catch (error) {
      console.error('Error stopping camera stream:', error);
      throw error;
    }
  }

  // Check if streaming is active
  async isStreamingActive() {
    try {
      return await UvcCameraModule.isStreamingActive();
    } catch (error) {
      console.error('Error checking streaming status:', error);
      throw error;
    }
  }

  // Check system cameras for UVC camera detection
  async checkSystemCameras() {
    try {
      return await UvcCameraModule.checkSystemCameras();
    } catch (error) {
      console.error('Error checking system cameras:', error);
      throw error;
    }
  }

  // Event listeners
  addListener(eventType, listener) {
    const subscription = this.eventEmitter.addListener(eventType, listener);
    this.listeners[eventType] = subscription;
    return subscription;
  }

  removeListener(eventType) {
    if (this.listeners[eventType]) {
      this.listeners[eventType].remove();
      delete this.listeners[eventType];
    }
  }

  removeAllListeners() {
    Object.keys(this.listeners).forEach(eventType => {
      this.removeListener(eventType);
    });
  }
}

export default new UvcCameraManager();
