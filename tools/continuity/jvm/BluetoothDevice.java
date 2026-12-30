package android.bluetooth;

import java.util.UUID;

public class BluetoothDevice {
    public static final int BOND_BONDED = 12;
    public int getBondState() { return BOND_BONDED; }
    public BluetoothSocket createRfcommSocketToServiceRecord(UUID uuid) {
        return new BluetoothSocket();
    }
}
