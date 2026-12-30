package android.bluetooth;

public class BluetoothAdapter {
    public boolean isEnabled() { return true; }
    public boolean isDiscovering() { return false; }
    public BluetoothDevice getRemoteDevice(String address) {
        if (!address.equals("00:11:22:33:44:55")) throw new AssertionError(address);
        return new BluetoothDevice();
    }
}
