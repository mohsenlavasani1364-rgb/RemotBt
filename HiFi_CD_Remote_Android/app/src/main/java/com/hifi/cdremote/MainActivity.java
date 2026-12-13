package com.hifi.cdremote;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends AppCompatActivity {

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int REQ_BT_PERMS = 101;

    private BluetoothAdapter btAdapter;
    private BluetoothSocket btSocket;
    private OutputStream outStream;
    private volatile boolean isConnected = false;

    private TextView tvState, tvTrack, tvElapsed, tvTotal, tvLog;
    private ProgressBar progressTrack;
    private Button btnConnect;
    private EditText etTrackNum;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvState = findViewById(R.id.tvState);
        tvTrack = findViewById(R.id.tvTrack);
        tvElapsed = findViewById(R.id.tvElapsed);
        tvTotal = findViewById(R.id.tvTotal);
        tvLog = findViewById(R.id.tvLog);
        progressTrack = findViewById(R.id.progressTrack);
        btnConnect = findViewById(R.id.btnConnect);
        etTrackNum = findViewById(R.id.etTrackNum);

        btAdapter = BluetoothAdapter.getDefaultAdapter();

        btnConnect.setOnClickListener(v -> {
            if (isConnected) {
                disconnect();
            } else {
                checkPermissionsAndShowDevices();
            }
        });

        findViewById(R.id.btnPlayPause).setOnClickListener(v -> sendCommand("P"));
        findViewById(R.id.btnStop).setOnClickListener(v -> sendCommand("S"));
        findViewById(R.id.btnNext).setOnClickListener(v -> sendCommand("N"));
        findViewById(R.id.btnPrev).setOnClickListener(v -> sendCommand("B"));
        findViewById(R.id.btnEject).setOnClickListener(v -> sendCommand("E"));
        findViewById(R.id.btnFwd).setOnClickListener(v -> sendCommand("F"));
        findViewById(R.id.btnRew).setOnClickListener(v -> sendCommand("R"));
        findViewById(R.id.btnDiag).setOnClickListener(v -> sendCommand("D"));

        findViewById(R.id.btnGoTrack).setOnClickListener(v -> {
            String num = etTrackNum.getText().toString().trim();
            if (!num.isEmpty()) {
                int trk = Integer.parseInt(num);
                if (trk >= 1 && trk <= 99) {
                    sendCommand(String.format("T%02d", trk));
                }
            }
        });
    }

    private void checkPermissionsAndShowDevices() {
        if (btAdapter == null) {
            Toast.makeText(this, "Bluetooth not supported", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN},
                        REQ_BT_PERMS);
                return;
            }
        }
        showPairedDevicesDialog();
    }

    @SuppressLint("MissingPermission")
    private void showPairedDevicesDialog() {
        Set<BluetoothDevice> paired = btAdapter.getBondedDevices();
        if (paired == null || paired.isEmpty()) {
            Toast.makeText(this, "No paired devices found. Pair HC-05 first.", Toast.LENGTH_LONG).show();
            return;
        }

        List<BluetoothDevice> devices = new ArrayList<>(paired);
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            names[i] = devices.get(i).getName() + " (" + devices.get(i).getAddress() + ")";
        }

        new AlertDialog.Builder(this)
                .setTitle("Select HC-05 Bluetooth")
                .setItems(names, (dialog, which) -> connectToDevice(devices.get(which)))
                .show();
    }

    @SuppressLint("MissingPermission")
    private void connectToDevice(BluetoothDevice device) {
        tvLog.setText("Connecting to " + device.getName() + "...");
        new Thread(() -> {
            try {
                btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                btAdapter.cancelDiscovery();
                btSocket.connect();
                outStream = btSocket.getOutputStream();
                isConnected = true;

                runOnUiThread(() -> {
                    btnConnect.setText("DISCONNECT");
                    tvState.setText("CONNECTED");
                    tvLog.setText("Connected to " + device.getName());
                });

                BufferedReader reader = new BufferedReader(new InputStreamReader(btSocket.getInputStream()));
                String line;
                while (isConnected && (line = reader.readLine()) != null) {
                    final String rx = line.trim();
                    runOnUiThread(() -> parseTelemetry(rx));
                }
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvLog.setText("Connection error: " + e.getMessage());
                    disconnect();
                });
            }
        }).start();
    }

    private void parseTelemetry(String line) {
        if (line.startsWith("STAT|")) {
            String[] parts = line.split("\\|");
            if (parts.length >= 6) {
                tvState.setText(parts[1]);
                tvTrack.setText("TRK " + parts[2] + "/" + parts[3]);
                tvElapsed.setText(parts[4]);
                tvTotal.setText(parts[5]);

                int elSec = parseMMSS(parts[4]);
                int totSec = parseMMSS(parts[5]);
                if (totSec > 0) {
                    int pct = Math.min(100, (elSec * 100) / totSec);
                    progressTrack.setProgress(pct);
                } else {
                    progressTrack.setProgress(0);
                }
            }
        } else {
            tvLog.setText(line);
        }
    }

    private int parseMMSS(String mmss) {
        try {
            String[] p = mmss.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) {
            return 0;
        }
    }

    private void sendCommand(String cmd) {
        if (!isConnected || outStream == null) {
            Toast.makeText(this, "Not connected to HC-05", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                outStream.write((cmd + "\n").getBytes());
                outStream.flush();
                runOnUiThread(() -> tvLog.setText("Sent: " + cmd));
            } catch (Exception e) {
                runOnUiThread(() -> tvLog.setText("Send failed: " + e.getMessage()));
            }
        }).start();
    }

    private void disconnect() {
        isConnected = false;
        try {
            if (btSocket != null) btSocket.close();
        } catch (Exception ignored) {}
        btnConnect.setText("CONNECT BT");
        tvState.setText("DISCONNECTED");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        disconnect();
    }
}
