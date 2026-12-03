package app.buddy.assistant;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

/**
 * The voice button of a car or Bluetooth headphones started Buddy (#119): listen through that headset's microphone,
 * not the phone's (in a pocket or a holder), for as long as Buddy listens. Best effort: without the Nearby devices
 * permission or a connected headset, the phone's microphone is used as before.
 */
final class HandsFree {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long FIRST_LISTEN_MS = 15_000, LONGEST_MS = 5 * 60_000;

    private HandsFree() {
    }

    static void start(Context c) {
        final Context app = c.getApplicationContext();
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return;
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return;
        try {
            adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    BluetoothHeadset headset = (BluetoothHeadset) proxy;
                    try {
                        java.util.List<BluetoothDevice> devices = headset.getConnectedDevices();
                        if (devices.isEmpty() || !headset.startVoiceRecognition(devices.get(0))) {
                            adapter.closeProfileProxy(BluetoothProfile.HEADSET, headset);
                            return;
                        }
                        watch(adapter, headset, devices.get(0), System.currentTimeMillis());
                    } catch (SecurityException e) {
                        adapter.closeProfileProxy(BluetoothProfile.HEADSET, headset);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                }
            }, BluetoothProfile.HEADSET);
        } catch (SecurityException ignored) {
        }
    }

    /** Give the headset's microphone back once Buddy stops listening (or never started, or at the latest). */
    private static void watch(BluetoothAdapter adapter, BluetoothHeadset headset, BluetoothDevice device, long since) {
        main.postDelayed(new Runnable() {
            boolean heard;

            @Override
            public void run() {
                long age = System.currentTimeMillis() - since;
                boolean on = Voice.listening() || CodexLive.on();
                heard |= on;
                if ((on || (!heard && age < FIRST_LISTEN_MS)) && age < LONGEST_MS) {
                    main.postDelayed(this, 1000);
                    return;
                }
                try {
                    headset.stopVoiceRecognition(device);
                } catch (SecurityException ignored) {
                }
                adapter.closeProfileProxy(BluetoothProfile.HEADSET, headset);
            }
        }, 1000);
    }
}
