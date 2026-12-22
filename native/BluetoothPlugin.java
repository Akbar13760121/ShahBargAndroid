package ir.shahbarg.pasur;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.ActivityCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

@CapacitorPlugin(name = "BluetoothGame")
public class BluetoothPlugin extends Plugin {
    private static final String SERVICE_NAME = "ShahBargPasur";
    private static final UUID SERVICE_UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66");
    private static final int REQ_BT_PERMS = 4042;

    private BluetoothAdapter adapter;
    private BluetoothServerSocket serverSocket;
    private BluetoothSocket socket;
    private OutputStream outStream;
    private volatile boolean connected = false;
    private volatile boolean hosting = false;
    private String role = "";
    private String peerName = "";
    private final Object lock = new Object();

    @Override
    public void load() {
        adapter = BluetoothAdapter.getDefaultAdapter();
    }

    private boolean hasBtPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ActivityCompat.checkSelfPermission(getContext(), Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestBtPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && getActivity() != null) {
            ActivityCompat.requestPermissions(
                    getActivity(),
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN},
                    REQ_BT_PERMS
            );
        }
    }

    private void emitStatus(String state, String message) {
        JSObject ret = new JSObject();
        ret.put("state", state);
        ret.put("connected", connected);
        ret.put("hosting", hosting);
        ret.put("role", role);
        ret.put("peerName", peerName);
        ret.put("message", message);
        notifyListeners("btStatus", ret);
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("connected", connected);
        ret.put("hosting", hosting);
        ret.put("role", role);
        ret.put("peerName", peerName);
        call.resolve(ret);
    }

    @PluginMethod
    public void getPairedDevices(PluginCall call) {
        if (adapter == null) {
            call.reject("این دستگاه از بلوتوث پشتیبانی نمی‌کند");
            return;
        }
        if (!hasBtPermission()) {
            requestBtPermission();
            call.reject("لطفاً مجوز بلوتوث را تأیید کنید و دوباره بزنید");
            return;
        }
        JSObject ret = new JSObject();
        ret.put("enabled", adapter.isEnabled());
        JSArray list = new JSArray();
        if (adapter.isEnabled()) {
            try {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice d : bonded) {
                        JSObject item = new JSObject();
                        item.put("name", d.getName() != null ? d.getName() : "دستگاه ناشناس");
                        item.put("address", d.getAddress());
                        list.put(item);
                    }
                }
            } catch (SecurityException e) {
                call.reject("مجوز دسترسی به بلوتوث صادر نشده است");
                return;
            }
        }
        ret.put("devices", list);
        call.resolve(ret);
    }

    @PluginMethod
    public void startHost(PluginCall call) {
        if (adapter == null || !adapter.isEnabled()) {
            call.reject("ابتدا بلوتوث گوشی را روشن کنید");
            return;
        }
        if (!hasBtPermission()) {
            requestBtPermission();
            call.reject("لطفاً مجوز بلوتوث را تأیید کنید و دوباره بزنید");
            return;
        }
        closeAll();
        role = "host";
        hosting = true;
        emitStatus("waiting", "منتظر اتصال گوشی دوم با بلوتوث...");

        Thread t = new Thread(() -> {
            try {
                synchronized (lock) {
                    serverSocket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID);
                }
                BluetoothSocket client = serverSocket.accept();
                if (client == null) return;
                synchronized (lock) {
                    try {
                        if (serverSocket != null) serverSocket.close();
                    } catch (Exception ignored) {}
                    serverSocket = null;
                    socket = client;
                    outStream = client.getOutputStream();
                    connected = true;
                    hosting = false;
                    try {
                        peerName = client.getRemoteDevice().getName();
                        if (peerName == null) peerName = "حریف";
                    } catch (SecurityException ignored) {
                        peerName = "حریف";
                    }
                }
                emitStatus("connected", "متصل شد به: " + peerName);
                readLoop(client);
            } catch (Exception e) {
                if (hosting) {
                    hosting = false;
                    connected = false;
                    emitStatus("error", "خطا در انتظار اتصال بلوتوث: " + e.getMessage());
                }
            }
        }, "ShahBargBTHost");
        t.setDaemon(true);
        t.start();

        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void connectHost(PluginCall call) {
        String address = call.getString("address", "");
        if (address == null || address.trim().isEmpty()) {
            call.reject("آدرس دستگاه نامعتبر است");
            return;
        }
        if (adapter == null || !adapter.isEnabled()) {
            call.reject("ابتدا بلوتوث گوشی را روشن کنید");
            return;
        }
        if (!hasBtPermission()) {
            requestBtPermission();
            call.reject("لطفاً مجوز بلوتوث را تأیید کنید و دوباره بزنید");
            return;
        }
        closeAll();
        role = "guest";
        emitStatus("connecting", "در حال اتصال به میزبان...");

        Thread t = new Thread(() -> {
            try {
                try {
                    adapter.cancelDiscovery();
                } catch (SecurityException ignored) {}
                BluetoothDevice device = adapter.getRemoteDevice(address);
                BluetoothSocket client = device.createRfcommSocketToServiceRecord(SERVICE_UUID);
                client.connect();
                synchronized (lock) {
                    socket = client;
                    outStream = client.getOutputStream();
                    connected = true;
                    hosting = false;
                    try {
                        peerName = device.getName() != null ? device.getName() : "میزبان";
                    } catch (SecurityException ignored) {
                        peerName = "میزبان";
                    }
                }
                emitStatus("connected", "متصل شد به: " + peerName);
                readLoop(client);
            } catch (Exception e) {
                connected = false;
                emitStatus("error", "اتصال ناموفق؛ مطمئن شو میزبان دکمه «میزبان شو» را زده است");
            }
        }, "ShahBargBTGuest");
        t.setDaemon(true);
        t.start();

        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    private void readLoop(BluetoothSocket activeSocket) {
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(activeSocket.getInputStream(), StandardCharsets.UTF_8)
            );
            String line;
            while (connected && (line = reader.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    JSObject msg = new JSObject();
                    msg.put("data", line);
                    notifyListeners("btMessage", msg);
                }
            }
        } catch (Exception ignored) {
        } finally {
            boolean wasConnected = connected;
            closeAll();
            if (wasConnected) {
                emitStatus("disconnected", "اتصال بلوتوث قطع شد");
            }
        }
    }

    @PluginMethod
    public void sendMessage(PluginCall call) {
        String data = call.getString("data", "");
        if (!connected || outStream == null) {
            call.reject("اتصال بلوتوث برقرار نیست");
            return;
        }
        try {
            byte[] bytes = (data + "\n").getBytes(StandardCharsets.UTF_8);
            synchronized (lock) {
                outStream.write(bytes);
                outStream.flush();
            }
            JSObject ret = new JSObject();
            ret.put("ok", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("خطا در ارسال داده: " + e.getMessage());
        }
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        closeAll();
        emitStatus("disconnected", "اتصال بلوتوث بسته شد");
        call.resolve(new JSObject().put("ok", true));
    }

    private void closeAll() {
        synchronized (lock) {
            connected = false;
            hosting = false;
            try { if (outStream != null) outStream.close(); } catch (Exception ignored) {}
            try { if (socket != null) socket.close(); } catch (Exception ignored) {}
            try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
            outStream = null;
            socket = null;
            serverSocket = null;
            peerName = "";
        }
    }

    @Override
    protected void handleOnDestroy() {
        closeAll();
        super.handleOnDestroy();
    }
}
