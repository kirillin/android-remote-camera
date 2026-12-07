package local.nexuswatch.camera;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class CaptureReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (CameraService.ACTION_CAPTURE.equals(intent.getAction())) {
            CameraService.captureNow(context);
        }
    }
}
