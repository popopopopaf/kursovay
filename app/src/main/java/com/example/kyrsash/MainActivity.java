package com.example.kyrsash;



import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Bundle;
import android.util.Log;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class MainActivity extends AppCompatActivity {

    // UI элементы
    private TextView moistureText, waterText, pumpText, statusText;
    private Button pumpButton, connectButton;

    // Bluetooth переменные
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothSocket socket;
    private InputStream inputStream;
    private OutputStream outputStream;
    private boolean connected = false;
    private volatile boolean readingData = false;

    // Для периодического чтения данных
    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> dataReadingTask;

    // Константы
    private static final UUID MY_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String DEVICE_ADDRESS = "00:00:00:00:00:00"; // ЗАМЕНИ НА СВОЙ!
    private static final String TAG = "PlantWateringApp";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        setupUI();

        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
        if (bluetoothAdapter == null) {
            Toast.makeText(this, R.string.bluetooth_not_supported, Toast.LENGTH_LONG).show();
            finish();
        }

        setupClickListeners();
    }

    private void setupUI() {
        moistureText = findViewById(R.id.moistureText);
        waterText = findViewById(R.id.waterText);
        pumpText = findViewById(R.id.pumpText);
        statusText = findViewById(R.id.statusText);
        pumpButton = findViewById(R.id.pumpButton);
        connectButton = findViewById(R.id.connectButton);
    }

    private void setupClickListeners() {
        connectButton.setOnClickListener(v -> {
            if (!connected) {
                connectToBluetooth();
            } else {
                disconnectBluetooth();
            }
        });

        pumpButton.setOnClickListener(v -> {
            if (connected) {
                if (getString(R.string.btn_pump_on).equals(pumpButton.getText().toString())) {
                    sendCommand("PUMP_ON");
                } else {
                    sendCommand("PUMP_OFF");
                }
            } else {
                Toast.makeText(this, R.string.connect_first, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void connectToBluetooth() {
        try {
            BluetoothDevice device = bluetoothAdapter.getRemoteDevice(DEVICE_ADDRESS);
            socket = device.createRfcommSocketToServiceRecord(MY_UUID);

            // Подключаемся в отдельном потоке
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    socket.connect();
                    inputStream = socket.getInputStream();
                    outputStream = socket.getOutputStream();
                    connected = true;

                    runOnUiThread(() -> updateConnectionStatus(true));
                    startReadingData();

                } catch (IOException e) {
                    connected = false;
                    Log.e(TAG, "Bluetooth connection error", e);
                    runOnUiThread(() ->
                            Toast.makeText(MainActivity.this, R.string.connect_error, Toast.LENGTH_SHORT).show()
                    );
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "Bluetooth setup error", e);
            Toast.makeText(this, getString(R.string.connect_error) + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void disconnectBluetooth() {
        try {
            connected = false;
            readingData = false;

            // Останавливаем задачу чтения данных
            if (dataReadingTask != null && !dataReadingTask.isCancelled()) {
                dataReadingTask.cancel(true);
            }

            if (scheduler != null) {
                scheduler.shutdown();
                scheduler = null;
            }

            if (socket != null) {
                socket.close();
            }

            runOnUiThread(() -> updateConnectionStatus(false));

        } catch (IOException e) {
            Log.e(TAG, "Bluetooth disconnect error", e);
        }
    }

    private void updateConnectionStatus(boolean isConnected) {
        if (isConnected) {
            statusText.setText(R.string.status_connected);
            statusText.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark));
            connectButton.setText(R.string.btn_disconnect);
            Toast.makeText(this, R.string.connect_success, Toast.LENGTH_SHORT).show();
        } else {
            statusText.setText(R.string.status_disconnected);
            statusText.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark));
            connectButton.setText(R.string.btn_connect);
            moistureText.setText(R.string.no_data);
            waterText.setText(R.string.no_data);
            waterText.setTextColor(ContextCompat.getColor(this, android.R.color.black));
            pumpText.setText(R.string.pump_off);
            pumpText.setTextColor(ContextCompat.getColor(this, android.R.color.black));
            pumpButton.setText(R.string.btn_pump_on);
        }
    }

    private void startReadingData() {
        readingData = true;

        // Создаем планировщик для периодического чтения данных
        scheduler = Executors.newScheduledThreadPool(1);

        dataReadingTask = scheduler.scheduleWithFixedDelay(() -> {
            if (!connected || !readingData) return;

            try {
                readAvailableData();
                sendCommand("GET_DATA");

            } catch (Exception e) {
                Log.e(TAG, "Data reading error", e);
                handleConnectionLost();
            }
        }, 0, 3, TimeUnit.SECONDS); // начальная задержка 0, период 3 секунды
    }

    private void readAvailableData() {
        try {
            byte[] buffer = new byte[1024];
            // Читаем все доступные данные
            while (inputStream.available() > 0) {
                int bytes = inputStream.read(buffer);
                if (bytes > 0) {
                    String receivedData = new String(buffer, 0, bytes);
                    processReceivedData(receivedData);
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Error reading available data", e);
            throw new RuntimeException(e);
        }
    }

    private void processReceivedData(String data) {
        String[] parts = data.split(",");

        if (parts.length == 3) {
            runOnUiThread(() -> {
                try {
                    // Влажность почвы
                    int moisture = Integer.parseInt(parts[0]);
                    moistureText.setText(getString(R.string.moisture_format, moisture));

                    // Вода в резервуаре (1 - есть, 0 - нет)
                    boolean waterAvailable = parts[1].equals("1");
                    waterText.setText(waterAvailable ?
                            getString(R.string.water_available) : getString(R.string.water_not_available));
                    waterText.setTextColor(ContextCompat.getColor(this,
                            waterAvailable ? android.R.color.holo_green_dark : android.R.color.holo_red_dark));

                    // Статус насоса (1 - вкл, 0 - выкл)
                    boolean pumpRunning = parts[2].equals("1");
                    pumpText.setText(pumpRunning ?
                            getString(R.string.pump_on) : getString(R.string.pump_off));
                    pumpText.setTextColor(ContextCompat.getColor(this,
                            pumpRunning ? android.R.color.holo_green_dark : android.R.color.holo_red_dark));
                    pumpButton.setText(pumpRunning ?
                            R.string.btn_pump_off : R.string.btn_pump_on);

                } catch (NumberFormatException e) {
                    Log.e(TAG, "Data parsing error: " + data, e);
                }
            });
        }
    }

    private void sendCommand(String command) {
        if (connected && outputStream != null) {
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    outputStream.write((command + "\n").getBytes());
                } catch (IOException e) {
                    Log.e(TAG, "Command sending error: " + command, e);
                    handleConnectionLost();
                }
            });
        }
    }

    private void handleConnectionLost() {
        connected = false;
        readingData = false;
        runOnUiThread(() -> {
            Toast.makeText(MainActivity.this, R.string.connection_lost, Toast.LENGTH_SHORT).show();
            disconnectBluetooth();
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        readingData = false;
        disconnectBluetooth();
    }
}