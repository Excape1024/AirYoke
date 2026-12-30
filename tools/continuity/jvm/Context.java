package android.content;

import android.bluetooth.BluetoothManager;
import java.io.File;

public class Context {
    public Context getApplicationContext() { return this; }
    public <T> T getSystemService(Class<T> type) {
        if (type != BluetoothManager.class) throw new AssertionError(type);
        return type.cast(new BluetoothManager());
    }
    public File getExternalFilesDir(String type) { return null; }
    public File getFilesDir() { return new File(System.getProperty("fixture.dir")); }
}
