package io.github.bags156.hyundailock;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Hears your phone join or leave the car's Bluetooth, for walk-away lock. */
public class CarBluetoothReceiver extends BroadcastReceiver {
    @android.annotation.SuppressLint("MissingPermission") // Only the address, which needs none; the broadcast itself needs Bluetooth access.
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean connected = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
        if (!connected && !BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            return;
        }
        BluetoothDevice device = device(intent);
        AppSettings settings = new AppSettings(context);
        String car = settings.walkAwayDevice();
        if (device == null || car == null || !car.equalsIgnoreCase(device.getAddress())) {
            return;
        }
        CarControl.get(context).onCarBluetooth(connected);
    }

    @SuppressWarnings("deprecation") // The typed getter is Android 13+.
    private static BluetoothDevice device(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }
}
