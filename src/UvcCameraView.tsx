import React from 'react';
import { requireNativeComponent, ViewStyle } from 'react-native';

interface UvcCameraViewProps {
  style?: ViewStyle;
  enabled?: boolean;
  onSurfaceReady?: (event: any) => void;
  onSurfaceChanged?: (event: any) => void;
  onSurfaceDestroyed?: (event: any) => void;
}

const NativeUvcCameraView = requireNativeComponent<UvcCameraViewProps>('UvcCameraView');

const UvcCameraView: React.FC<UvcCameraViewProps> = (props) => {
  return <NativeUvcCameraView {...props} />;
};

export default UvcCameraView;
