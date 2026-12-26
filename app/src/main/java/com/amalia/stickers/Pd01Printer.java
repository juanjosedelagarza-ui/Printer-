package com.amalia.stickers;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressLint("MissingPermission")
public class Pd01Printer {

    public static final UUID SERVICE_UUID = UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb");
    public static final UUID WRITE_UUID   = UUID.fromString("0000ae01-0000-1000-8000-00805f9b34fb");
    public static final UUID NOTIFY_UUID  = UUID.fromString("0000ae02-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD_UUID   = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static final int WIDTH = 384;
    private static final int QUALITY_BYTE = 0x33;

    private static final byte[] START_LATTICE = new byte[]{
            (byte) 0xaa, 0x55, 0x17, 0x38, 0x44, 0x5f, 0x5f, 0x5f, 0x44, 0x38, 0x2c
    };
    private static final byte[] FINISH_LATTICE = new byte[]{
            (byte) 0xaa, 0x55, 0x17, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x17
    };

    public interface Listener {
        void onConnectionChanged(boolean connected, String message, boolean isError);
        void onProgress(String status);
        void onPrintFinished(boolean success, String message);
    }

    private static class RowPacket {
        final byte[] packet;
        final int dots;

        RowPacket(byte[] packet, int dots) {
            this.packet = packet;
            this.dots = dots;
        }
    }

    private final Context context;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic writeChar;
    private volatile BluetoothGattCharacteristic notifyChar;
    private volatile boolean connected = false;
    private volatile boolean printerPaused = false;
    private volatile boolean busy = false;
    private volatile int maxChunk = 20;
    private volatile int writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
    private volatile CountDownLatch writeLatch;

    private final AtomicBoolean notifyStarted = new AtomicBoolean(false);
    private final AtomicBoolean setupFinished = new AtomicBoolean(false);

    public Pd01Printer(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && gatt != null && writeChar != null;
    }

    public boolean isBusy() {
        return busy;
    }

    public void connectByAddress(String mac, String displayName) {
        BluetoothManager bm = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            postConnection(false, "Enciende el Bluetooth primero", true);
            return;
        }

        disconnectInternal(false);
        notifyStarted.set(false);
        setupFinished.set(false);
        printerPaused = false;
        maxChunk = 20;

        try {
            BluetoothDevice device = adapter.getRemoteDevice(mac);
            String label = (displayName != null && !displayName.isEmpty()) ? displayName : "PD01";
            postConnection(false, "Conectando a " + label + "...", false);
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                postConnection(false, "No se pudo iniciar la conexión", true);
            }
        } catch (IllegalArgumentException e) {
            postConnection(false, "Dirección de impresora inválida", true);
        }
    }

    public void disconnect() {
        disconnectInternal(true);
    }

    private void disconnectInternal(boolean notify) {
        BluetoothGatt old = gatt;
        gatt = null;
        writeChar = null;
        notifyChar = null;
        connected = false;
        printerPaused = false;
        CountDownLatch latch = writeLatch;
        if (latch != null) latch.countDown();
        if (old != null) {
            try { old.disconnect(); } catch (Exception ignored) {}
            try { old.close(); } catch (Exception ignored) {}
        }
        if (notify) {
            postConnection(false, "Impresora desconectada", false);
        }
    }

    public void close() {
        disconnectInternal(false);
        executor.shutdownNow();
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (g != gatt) return;
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (!g.discoverServices()) {
                    disconnectInternal(false);
                    postConnection(false, "No se pudieron leer los servicios BLE", true);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnectInternal(false);
                postConnection(false, "Impresora desconectada", status != BluetoothGatt.GATT_SUCCESS);
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                disconnectInternal(false);
                postConnection(false, "Error leyendo la impresora", true);
                return;
            }
            BluetoothGattService svc = g.getService(SERVICE_UUID);
            if (svc == null) {
                disconnectInternal(false);
                postConnection(false, "Este equipo no parece ser una PD01", true);
                return;
            }
            writeChar = svc.getCharacteristic(WRITE_UUID);
            if (writeChar == null) {
                disconnectInternal(false);
                postConnection(false, "Canal de impresión no encontrado", true);
                return;
            }
            int props = writeChar.getProperties();
            boolean hasNoResp = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
            writeType = hasNoResp
                    ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                writeChar.setWriteType(writeType);
            }

            notifyChar = svc.getCharacteristic(NOTIFY_UUID);

            final BluetoothGatt active = g;
            mainHandler.postDelayed(() -> {
                if (active == gatt && !notifyStarted.get()) {
                    enableNotifications(active);
                }
            }, 1500);

            if (!g.requestMtu(185)) {
                enableNotifications(g);
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (g != gatt) return;
            if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                maxChunk = Math.min(mtu - 3, 180);
            } else {
                maxChunk = 20;
            }
            enableNotifications(g);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            if (g != gatt) return;
            finishSetup(g);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
            CountDownLatch l = writeLatch;
            if (l != null) l.countDown();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic, byte[] value) {
            handleNotify(value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                handleNotify(characteristic.getValue());
            }
        }
    };

    private void enableNotifications(BluetoothGatt g) {
        if (!notifyStarted.compareAndSet(false, true)) return;
        if (notifyChar == null) {
            finishSetup(g);
            return;
        }
        g.setCharacteristicNotification(notifyChar, true);
        BluetoothGattDescriptor cccd = notifyChar.getDescriptor(CCCD_UUID);
        if (cccd == null) {
            finishSetup(g);
            return;
        }
        boolean started;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            started = g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    == BluetoothStatusCodes.SUCCESS;
        } else {
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            started = g.writeDescriptor(cccd);
        }
        if (!started) {
            finishSetup(g);
        } else {
            final BluetoothGatt active = g;
            mainHandler.postDelayed(() -> {
                if (active == gatt && !setupFinished.get()) {
                    finishSetup(active);
                }
            }, 1200);
        }
    }

    private void finishSetup(BluetoothGatt g) {
        if (!setupFinished.compareAndSet(false, true)) return;
        if (g != gatt) return;
        connected = true;
        String name = null;
        try { name = g.getDevice().getName(); } catch (Exception ignored) {}
        String label = (name != null && !name.isEmpty()) ? name : "PD01";
        postConnection(true, "Conectada a " + label, false);

        executor.execute(() -> {
            try {
                writePacket(buildPacket(0xA3, new byte[]{0x00}));
            } catch (Exception ignored) {}
        });
    }

    private void handleNotify(byte[] data) {
        if (data != null && data.length >= 7
                && (data[0] & 0xFF) == 0x51
                && (data[1] & 0xFF) == 0x78
                && (data[2] & 0xFF) == 0xAE) {
            int flag = data[6] & 0xFF;
            if (flag == 0x10) {
                printerPaused = true;
            } else if (flag == 0x00) {
                printerPaused = false;
            }
        }
    }

    public void printBitmap(Bitmap bwBitmap, int mode, int energyPct, int copies, int endFeedSteps) {
        if (!isConnected() || busy) return;
        busy = true;
        printerPaused = false;

        final int h = bwBitmap.getHeight();
        final int[] pixels = new int[WIDTH * h];
        bwBitmap.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, h);
        final int safeEnergy = Math.max(40, Math.min(100, energyPct));
        final int energyByte = Math.round((safeEnergy / 100f) * 255f);
        final int safeCopies = Math.max(1, Math.min(10, copies));
        final int safeEndFeed = Math.max(0, Math.min(255, endFeedSteps));

        executor.execute(() -> {
            try {
                List<RowPacket> rows = new ArrayList<>(h);
                for (int y = 0; y < h; y++) {
                    byte[] row = new byte[48];
                    int dots = 0;
                    int base = y * WIDTH;
                    for (int x = 0; x < WIDTH; x++) {
                        int lum = (pixels[base + x] >> 16) & 0xFF;
                        if (lum < 128) {
                            row[x >> 3] |= (byte) (1 << (x & 7));
                            dots++;
                        }
                    }
                    rows.add(new RowPacket(buildPacket(0xA2, row), dots));
                }

                for (int c = 0; c < safeCopies; c++) {
                    String prefix = safeCopies > 1 ? "Copia " + (c + 1) + "/" + safeCopies + " · " : "";
                    postProgress(prefix + "Iniciando...");

                    writePacket(buildPacket(0xA4, new byte[]{(byte) QUALITY_BYTE}));
                    Thread.sleep(25);
                    writePacket(buildPacket(0xAF, new byte[]{(byte) energyByte, (byte) energyByte}));
                    Thread.sleep(25);
                    writePacket(buildPacket(0xBE, new byte[]{(byte) (mode & 0xFF)}));
                    Thread.sleep(25);
                    writePacket(buildPacket(0xA6, START_LATTICE));
                    Thread.sleep(25);

                    for (int i = 0; i < rows.size(); i++) {
                        waitIfPaused();
                        RowPacket rp = rows.get(i);
                        writePacket(rp.packet);

                        long waitMs = 25;
                        if (rp.dots == 0) {
                            waitMs = 12;
                        } else if (rp.dots > 100) {
                            waitMs = 25 + Math.round(((rp.dots - 100f) / (WIDTH - 100f)) * 45f);
                        }
                        Thread.sleep(waitMs);

                        if (i % 15 == 0) {
                            int pct = Math.round((i * 100f) / Math.max(1, rows.size()));
                            postProgress(prefix + "Imprimiendo " + pct + "%");
                        }
                    }

                    boolean isLast = (c == safeCopies - 1);
                    int feed = isLast ? safeEndFeed : 0x0C;
                    writePacket(buildPacket(0xA1, new byte[]{(byte) (feed & 0xFF), (byte) ((feed >> 8) & 0xFF)}));
                    Thread.sleep(30);
                    writePacket(buildPacket(0xA6, FINISH_LATTICE));

                    if (!isLast) {
                        Thread.sleep(300);
                    }
                }
                postFinished(true, "¡Listo para cortar!");
            } catch (Exception e) {
                postFinished(false, "Error al imprimir: " + e.getMessage());
            } finally {
                busy = false;
            }
        });
    }

    public void feedPaper(int steps) {
        if (!isConnected() || busy) return;
        busy = true;
        final int safeSteps = Math.max(10, Math.min(255, steps));
        executor.execute(() -> {
            try {
                writePacket(buildPacket(0xA1, new byte[]{(byte) (safeSteps & 0xFF), 0x00}));
                postFinished(true, "Papel avanzado");
            } catch (Exception e) {
                postFinished(false, "No se pudo avanzar el papel");
            } finally {
                busy = false;
            }
        });
    }

    private void waitIfPaused() throws InterruptedException {
        int waited = 0;
        while (printerPaused && waited < 2000) {
            Thread.sleep(50);
            waited += 50;
        }
        if (waited >= 2000) {
            printerPaused = false;
        }
    }

    private void writePacket(byte[] packet) throws IOException, InterruptedException {
        int step = Math.max(20, maxChunk);
        for (int offset = 0; offset < packet.length; offset += step) {
            int end = Math.min(packet.length, offset + step);
            byte[] chunk = Arrays.copyOfRange(packet, offset, end);
            boolean sent = false;
            for (int attempt = 0; attempt < 4; attempt++) {
                if (!connected) {
                    throw new IOException("Impresora desconectada");
                }
                writeLatch = new CountDownLatch(1);
                if (writeChunkOnce(chunk)) {
                    writeLatch.await(500, TimeUnit.MILLISECONDS);
                    sent = true;
                    break;
                }
                Thread.sleep(25);
            }
            if (!sent) {
                throw new IOException("No se pudo enviar por Bluetooth");
            }
            if (end < packet.length) {
                Thread.sleep(8);
            }
        }
    }

    private boolean writeChunkOnce(byte[] chunk) {
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = writeChar;
        if (g == null || ch == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return g.writeCharacteristic(ch, chunk, writeType) == BluetoothStatusCodes.SUCCESS;
        } else {
            ch.setWriteType(writeType);
            ch.setValue(chunk);
            return g.writeCharacteristic(ch);
        }
    }

    private static int crc8(byte[] bytes) {
        int crc = 0;
        for (byte b : bytes) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x80) != 0) {
                    crc = ((crc << 1) ^ 0x07) & 0xFF;
                } else {
                    crc = (crc << 1) & 0xFF;
                }
            }
        }
        return crc & 0xFF;
    }

    private static byte[] buildPacket(int cmd, byte[] payload) {
        int len = payload.length;
        byte[] pkt = new byte[8 + len];
        pkt[0] = 0x51;
        pkt[1] = 0x78;
        pkt[2] = (byte) (cmd & 0xFF);
        pkt[3] = 0x00;
        pkt[4] = (byte) (len & 0xFF);
        pkt[5] = (byte) ((len >> 8) & 0xFF);
        System.arraycopy(payload, 0, pkt, 6, len);
        pkt[6 + len] = (byte) crc8(payload);
        pkt[7 + len] = (byte) 0xFF;
        return pkt;
    }

    private void postConnection(boolean ok, String msg, boolean err) {
        mainHandler.post(() -> listener.onConnectionChanged(ok, msg, err));
    }

    private void postProgress(String msg) {
        mainHandler.post(() -> listener.onProgress(msg));
    }

    private void postFinished(boolean ok, String msg) {
        mainHandler.post(() -> listener.onPrintFinished(ok, msg));
    }
}
