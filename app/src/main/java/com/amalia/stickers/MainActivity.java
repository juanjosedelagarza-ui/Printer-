package com.amalia.stickers;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity implements Pd01Printer.Listener {

    private static final String PREFS = "pd01_prefs";
    private static final String KEY_MAC = "printer_mac";
    private static final String KEY_NAME = "printer_name";
    private static final String KEY_ENERGY_DRAW = "energy_draw";
    private static final String KEY_ENERGY_PHOTO = "energy_photo";
    private static final String KEY_FEED_END = "feed_end";

    private static final int REQ_BLE_PERMS = 101;
    private static final int REQ_ENABLE_BT = 102;
    private static final int REQ_PICK_IMAGE = 103;

    private static final int TAB_IMAGEN = 0;
    private static final int TAB_PIZARRA = 1;

    private SharedPreferences prefs;
    private Pd01Printer printer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView statusPill;
    private TextView tabImagen;
    private TextView tabPizarra;
    private LinearLayout imagenContainer;
    private LinearLayout pizarraContainer;
    private ImageView previewImage;
    private TextView modeBadge;
    private DrawingView drawingView;
    private Button toolThin, toolThick, toolEraser;
    private Button btnMinus, btnPlus, btnPrint, btnFeed;
    private TextView copiesText;

    private int activeTab = TAB_IMAGEN;
    private int copies = 1;
    private ImageProcessor.Result currentResult;

    private BluetoothLeScanner activeScanner;
    private ScanCallback activeScanCallback;
    private Runnable stopScanRunnable;
    private boolean pendingConnectDialog = false;

    private static class FoundDevice {
        final String name;
        final String address;
        final boolean preferred;

        FoundDevice(String name, String address, boolean preferred) {
            this.name = name;
            this.address = address;
            this.preferred = preferred;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        printer = new Pd01Printer(this, this);

        buildUI();

        currentResult = ImageProcessor.createSampleResult();
        showResult(currentResult);
        updateTabUI();
        updateCopiesUI();
        updateToolSelection(toolThick);
        drawingView.setPenMode(false, 0.030f);

        handleIncomingIntent(getIntent());

        String savedMac = prefs.getString(KEY_MAC, null);
        if (savedMac != null && hasBlePermissions() && isBluetoothOn()) {
            printer.connectByAddress(savedMac, prefs.getString(KEY_NAME, "PD01"));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        stopBleScan();
        if (printer != null) printer.close();
        super.onDestroy();
    }

    private void buildUI() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.parseColor("#F4F4F6"));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(14), dp(18), dp(14), dp(24));
        scroll.addView(outer);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(roundRect(Color.WHITE, 20, 0, 0));
        card.setElevation(dp(3));
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Título (mantener presionado abre ajustes ocultos)
        TextView title = new TextView(this);
        title.setText("Stickers PD01");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#111827"));
        title.setGravity(Gravity.CENTER);
        title.setOnLongClickListener(v -> {
            showParentSettings();
            return true;
        });
        card.addView(title);

        // Pastilla de estado / conexión
        statusPill = new TextView(this);
        statusPill.setText("Toca aquí para conectar tu PD01");
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusPill.setBackground(roundRect(Color.parseColor("#F0F2F5"), 12, 0, 0));
        statusPill.setTextColor(Color.parseColor("#374151"));
        statusPill.setOnClickListener(v -> onConnectionPillClicked());
        LinearLayout.LayoutParams statusLp = matchWrap();
        statusLp.topMargin = dp(10);
        card.addView(statusPill, statusLp);

        // Pestañas Imagen / Pizarra
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(roundRect(Color.parseColor("#F0F2F5"), 12, 0, 0));
        LinearLayout.LayoutParams tabsLp = matchWrap();
        tabsLp.topMargin = dp(12);
        card.addView(tabs, tabsLp);

        tabImagen = buildTabButton("Imagen");
        tabPizarra = buildTabButton("Pizarra");
        tabImagen.setOnClickListener(v -> { activeTab = TAB_IMAGEN; updateTabUI(); });
        tabPizarra.setOnClickListener(v -> { activeTab = TAB_PIZARRA; updateTabUI(); });
        tabs.addView(tabImagen, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tabPizarra, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Contenedor pestaña Imagen
        imagenContainer = new LinearLayout(this);
        imagenContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams contLp = matchWrap();
        contLp.topMargin = dp(12);
        card.addView(imagenContainer, contLp);

        Button btnPick = buildStyledButton("Elegir dibujo o foto", "#EEF2FF", "#1E3A8A", 15, 48);
        GradientDrawable pickBg = roundRect(Color.parseColor("#EEF2FF"), 12, dp(2), Color.parseColor("#93C5FD"));
        pickBg.setStroke(dp(2), Color.parseColor("#93C5FD"), dp(6), dp(4));
        btnPick.setBackground(pickBg);
        btnPick.setOnClickListener(v -> openImagePicker());
        imagenContainer.addView(btnPick);

        LinearLayout previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setGravity(Gravity.CENTER_HORIZONTAL);
        previewBox.setPadding(dp(10), dp(10), dp(10), dp(10));
        previewBox.setBackground(roundRect(Color.parseColor("#FAFAFA"), 14, dp(1), Color.parseColor("#E5E7EB")));
        LinearLayout.LayoutParams pBoxLp = matchWrap();
        pBoxLp.topMargin = dp(10);
        imagenContainer.addView(previewBox, pBoxLp);

        previewImage = new ImageView(this);
        previewImage.setAdjustViewBounds(true);
        previewImage.setMaxHeight(dp(300));
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewImage.setBackgroundColor(Color.WHITE);
        previewBox.addView(previewImage, matchWrap());

        modeBadge = new TextView(this);
        modeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        modeBadge.setTypeface(Typeface.DEFAULT_BOLD);
        modeBadge.setTextColor(Color.parseColor("#4B5563"));
        modeBadge.setBackground(roundRect(Color.parseColor("#F3F4F6"), 999, 0, 0));
        modeBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.topMargin = dp(8);
        previewBox.addView(modeBadge, badgeLp);

        // Contenedor pestaña Pizarra
        pizarraContainer = new LinearLayout(this);
        pizarraContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pizLp = matchWrap();
        pizLp.topMargin = dp(12);
        card.addView(pizarraContainer, pizLp);

        FrameLayout canvasWrap = new FrameLayout(this);
        canvasWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        canvasWrap.setBackground(roundRect(Color.parseColor("#D1D5DB"), 12, 0, 0));
        drawingView = new DrawingView(this);
        canvasWrap.addView(drawingView, matchWrap());
        pizarraContainer.addView(canvasWrap, matchWrap());

        // Herramientas fila 1
        LinearLayout toolRow1 = new LinearLayout(this);
        toolRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tr1Lp = matchWrap();
        tr1Lp.topMargin = dp(8);
        pizarraContainer.addView(toolRow1, tr1Lp);

        toolThin = buildMiniToolButton("Fino");
        toolThick = buildMiniToolButton("Grueso");
        toolEraser = buildMiniToolButton("Borrador");
        Button toolText = buildMiniToolButton("Texto");

        toolThin.setOnClickListener(v -> { drawingView.setPenMode(false, 0.014f); updateToolSelection(toolThin); });
        toolThick.setOnClickListener(v -> { drawingView.setPenMode(false, 0.030f); updateToolSelection(toolThick); });
        toolEraser.setOnClickListener(v -> { drawingView.setPenMode(true, 0.070f); updateToolSelection(toolEraser); });
        toolText.setOnClickListener(v -> showAddTextDialog());

        addEqualChild(toolRow1, toolThin, 4);
        addEqualChild(toolRow1, toolThick, 4);
        addEqualChild(toolRow1, toolEraser, 4);
        addEqualChild(toolRow1, toolText, 0);

        // Herramientas fila 2
        LinearLayout toolRow2 = new LinearLayout(this);
        toolRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tr2Lp = matchWrap();
        tr2Lp.topMargin = dp(6);
        pizarraContainer.addView(toolRow2, tr2Lp);

        Button btnUndo = buildStyledButton("Deshacer", "#F3F4F6", "#111827", 13, 40);
        Button btnClear = buildStyledButton("Borrar todo", "#FEECEB", "#991B1B", 13, 40);
        btnUndo.setOnClickListener(v -> drawingView.undo());
        btnClear.setOnClickListener(v -> drawingView.clear());
        addEqualChild(toolRow2, btnUndo, 6);
        addEqualChild(toolRow2, btnClear, 0);

        // Selector de copias
        LinearLayout copiesRow = new LinearLayout(this);
        copiesRow.setOrientation(LinearLayout.HORIZONTAL);
        copiesRow.setGravity(Gravity.CENTER_VERTICAL);
        copiesRow.setPadding(dp(12), dp(8), dp(12), dp(8));
        copiesRow.setBackground(roundRect(Color.parseColor("#F7F7F9"), 12, 0, 0));
        LinearLayout.LayoutParams copLp = matchWrap();
        copLp.topMargin = dp(12);
        card.addView(copiesRow, copLp);

        TextView copLabel = new TextView(this);
        copLabel.setText("Copias");
        copLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        copLabel.setTypeface(Typeface.DEFAULT_BOLD);
        copLabel.setTextColor(Color.parseColor("#1F2937"));
        copiesRow.addView(copLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnMinus = buildStyledButton("−", "#FFFFFF", "#111827", 20, 42);
        btnMinus.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        btnMinus.setOnClickListener(v -> {
            if (copies > 1) { copies--; updateCopiesUI(); }
        });
        copiesRow.addView(btnMinus, new LinearLayout.LayoutParams(dp(44), dp(42)));

        copiesText = new TextView(this);
        copiesText.setText("1");
        copiesText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        copiesText.setTypeface(Typeface.DEFAULT_BOLD);
        copiesText.setTextColor(Color.parseColor("#111827"));
        copiesText.setGravity(Gravity.CENTER);
        copiesRow.addView(copiesText, new LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.WRAP_CONTENT));

        btnPlus = buildStyledButton("+", "#FFFFFF", "#111827", 20, 42);
        btnPlus.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        btnPlus.setOnClickListener(v -> {
            if (copies < 10) { copies++; updateCopiesUI(); }
        });
        copiesRow.addView(btnPlus, new LinearLayout.LayoutParams(dp(44), dp(42)));

        // Botón principal Imprimir
        btnPrint = buildStyledButton("Imprimir sticker", "#2563EB", "#FFFFFF", 17, 54);
        btnPrint.setOnClickListener(v -> onPrintClicked());
        LinearLayout.LayoutParams printLp = matchWrap();
        printLp.topMargin = dp(12);
        card.addView(btnPrint, printLp);

        // Botón Sacar papel para cortar
        btnFeed = buildStyledButton("Sacar papel para cortar", "#E5E7EB", "#111827", 14, 44);
        btnFeed.setOnClickListener(v -> {
            if (!printer.isConnected()) {
                Toast.makeText(this, "Primero conecta la impresora", Toast.LENGTH_SHORT).show();
                ensureBleAndShowScanner();
                return;
            }
            setPrintingState(true);
            printer.feedPaper(80);
        });
        LinearLayout.LayoutParams feedLp = matchWrap();
        feedLp.topMargin = dp(8);
        card.addView(btnFeed, feedLp);

        setContentView(scroll);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String type = intent.getType();
        if (Intent.ACTION_SEND.equals(action) && type != null && type.startsWith("image/")) {
            Uri uri = extractSharedUri(intent);
            if (uri != null) {
                loadImageFromUri(uri);
                activeTab = TAB_IMAGEN;
                updateTabUI();
            }
        }
    }

    private Uri extractSharedUri(Intent intent) {
        Uri uri;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        } else {
            uri = getLegacyStreamUri(intent);
        }
        if (uri == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
            uri = intent.getClipData().getItemAt(0).getUri();
        }
        return uri;
    }

    @SuppressWarnings("deprecation")
    private Uri getLegacyStreamUri(Intent intent) {
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    private void openImagePicker() {
        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
        pick.setType("image/*");
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(pick, "Elegir imagen"), REQ_PICK_IMAGE);
    }

    private void loadImageFromUri(Uri uri) {
        modeBadge.setText("Procesando...");
        new Thread(() -> {
            try {
                Bitmap raw = ImageProcessor.decodeFromUri(getContentResolver(), uri);
                ImageProcessor.Result res = ImageProcessor.process(raw, false);
                if (raw != res.bitmap) raw.recycle();
                mainHandler.post(() -> {
                    currentResult = res;
                    showResult(res);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    modeBadge.setText("No se pudo abrir la imagen");
                    Toast.makeText(this, "Error al abrir imagen", Toast.LENGTH_SHORT).show();
                });
            }
        }).start();
    }

    private void showResult(ImageProcessor.Result res) {
        previewImage.setImageBitmap(res.bitmap);
        modeBadge.setText(res.label);
    }

    private void onPrintClicked() {
        if (printer.isBusy()) return;
        if (!printer.isConnected()) {
            Toast.makeText(this, "Conecta tu PD01 primero", Toast.LENGTH_SHORT).show();
            ensureBleAndShowScanner();
            return;
        }

        ImageProcessor.Result job;
        if (activeTab == TAB_PIZARRA) {
            if (drawingView.isEmpty()) {
                Toast.makeText(this, "Primero dibuja algo en la pizarra", Toast.LENGTH_SHORT).show();
                return;
            }
            Bitmap drawn = drawingView.exportBitmap();
            job = ImageProcessor.process(drawn, true);
            drawn.recycle();
            if (job.isBlank) {
                Toast.makeText(this, "La pizarra está vacía", Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            job = currentResult;
        }

        int energyDraw = prefs.getInt(KEY_ENERGY_DRAW, 95);
        int energyPhoto = prefs.getInt(KEY_ENERGY_PHOTO, 80);
        int endFeed = prefs.getInt(KEY_FEED_END, 100);
        int energy = job.isPhoto ? energyPhoto : energyDraw;

        setPrintingState(true);
        printer.printBitmap(job.bitmap, job.mode, energy, copies, endFeed);
    }

    private void onConnectionPillClicked() {
        if (printer.isBusy()) return;
        if (printer.isConnected()) {
            new AlertDialog.Builder(this)
                    .setTitle("Impresora conectada")
                    .setItems(new String[]{"Buscar otra impresora", "Desconectar"}, (d, which) -> {
                        if (which == 0) {
                            ensureBleAndShowScanner();
                        } else {
                            printer.disconnect();
                        }
                    })
                    .setNegativeButton("Cerrar", null)
                    .show();
        } else {
            ensureBleAndShowScanner();
        }
    }

    private void ensureBleAndShowScanner() {
        if (!hasBlePermissions()) {
            pendingConnectDialog = true;
            requestBlePermissions();
            return;
        }
        if (!isBluetoothOn()) {
            pendingConnectDialog = true;
            promptEnableBluetooth();
            return;
        }
        showDevicePicker();
    }

    private boolean hasBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            }, REQ_BLE_PERMS);
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION
            }, REQ_BLE_PERMS);
        }
    }

    private boolean isBluetoothOn() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        return adapter != null && adapter.isEnabled();
    }

    @SuppressLint("MissingPermission")
    private void promptEnableBluetooth() {
        try {
            Intent enableBt = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            startActivityForResult(enableBt, REQ_ENABLE_BT);
        } catch (Exception e) {
            Toast.makeText(this, "Enciende el Bluetooth desde Ajustes", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BLE_PERMS && hasBlePermissions()) {
            if (pendingConnectDialog) {
                pendingConnectDialog = false;
                ensureBleAndShowScanner();
            }
        } else if (requestCode == REQ_BLE_PERMS) {
            pendingConnectDialog = false;
            Toast.makeText(this, "Se necesitan permisos de Bluetooth", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadImageFromUri(data.getData());
        } else if (requestCode == REQ_ENABLE_BT && resultCode == RESULT_OK && pendingConnectDialog) {
            pendingConnectDialog = false;
            showDevicePicker();
        }
    }

    @SuppressLint("MissingPermission")
    private void showDevicePicker() {
        stopBleScan();
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Enciende el Bluetooth", Toast.LENGTH_SHORT).show();
            return;
        }
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            Toast.makeText(this, "No se pudo iniciar el escáner Bluetooth", Toast.LENGTH_SHORT).show();
            return;
        }

        List<FoundDevice> devices = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ArrayAdapter<String> listAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Buscando impresora PD01...")
                .setAdapter(listAdapter, (d, which) -> {
                    stopBleScan();
                    FoundDevice fd = devices.get(which);
                    prefs.edit().putString(KEY_MAC, fd.address).putString(KEY_NAME, fd.name).apply();
                    printer.connectByAddress(fd.address, fd.name);
                })
                .setNegativeButton("Cancelar", (d, w) -> stopBleScan())
                .create();
        dialog.setOnDismissListener(d -> stopBleScan());
        dialog.show();

        ParcelUuid serviceUuid = new ParcelUuid(Pd01Printer.SERVICE_UUID);
        activeScanner = scanner;
        activeScanCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                BluetoothDevice dev = result.getDevice();
                if (dev == null) return;
                String addr = dev.getAddress();
                if (seen.contains(addr)) return;

                String name = null;
                try { name = dev.getName(); } catch (Exception ignored) {}
                if ((name == null || name.trim().isEmpty()) && result.getScanRecord() != null) {
                    name = result.getScanRecord().getDeviceName();
                }

                boolean hasSvc = result.getScanRecord() != null
                        && result.getScanRecord().getServiceUuids() != null
                        && result.getScanRecord().getServiceUuids().contains(serviceUuid);

                if (!hasSvc && (name == null || name.trim().isEmpty())) return;

                seen.add(addr);
                String safeName = (name == null || name.trim().isEmpty()) ? "Impresora BLE" : name.trim();
                String upper = safeName.toUpperCase();
                boolean preferred = hasSvc || upper.contains("PD01") || upper.contains("GB")
                        || upper.contains("GT") || upper.contains("MX") || upper.contains("YHK")
                        || upper.contains("PRINT");

                FoundDevice entry = new FoundDevice(safeName, addr, preferred);
                mainHandler.post(() -> {
                    if (preferred) {
                        devices.add(0, entry);
                        labels.add(0, "★ " + safeName);
                    } else {
                        devices.add(entry);
                        labels.add(safeName);
                    }
                    listAdapter.notifyDataSetChanged();
                    dialog.setTitle("Elige tu impresora");
                });
            }
        };

        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanner.startScan(null, settings, activeScanCallback);

        stopScanRunnable = () -> {
            stopBleScan();
            if (dialog.isShowing() && devices.isEmpty()) {
                dialog.setTitle("No se encontró ninguna impresora");
            }
        };
        mainHandler.postDelayed(stopScanRunnable, 8000);
    }

    @SuppressLint("MissingPermission")
    private void stopBleScan() {
        if (stopScanRunnable != null) {
            mainHandler.removeCallbacks(stopScanRunnable);
            stopScanRunnable = null;
        }
        if (activeScanner != null && activeScanCallback != null) {
            try { activeScanner.stopScan(activeScanCallback); } catch (Exception ignored) {}
        }
        activeScanner = null;
        activeScanCallback = null;
    }

    private void showAddTextDialog() {
        EditText input = new EditText(this);
        input.setHint("Ej. AMALIA o ¡Hola!");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        int pad = dp(18);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, dp(8), pad, 0);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Agregar texto")
                .setView(wrap)
                .setPositiveButton("Poner", (d, w) -> drawingView.addText(input.getText().toString()))
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void showParentSettings() {
        int curDraw = prefs.getInt(KEY_ENERGY_DRAW, 95);
        int curPhoto = prefs.getInt(KEY_ENERGY_PHOTO, 80);
        int curFeed = prefs.getInt(KEY_FEED_END, 100);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        TextView lblDraw = new TextView(this);
        lblDraw.setText("Oscuridad dibujos: " + curDraw + "%");
        SeekBar sbDraw = new SeekBar(this);
        sbDraw.setMax(50);
        sbDraw.setProgress(Math.max(0, Math.min(50, curDraw - 50)));
        sbDraw.setOnSeekBarChangeListener(simpleSeek(p -> lblDraw.setText("Oscuridad dibujos: " + (50 + p) + "%")));

        TextView lblPhoto = new TextView(this);
        lblPhoto.setText("Oscuridad fotos: " + curPhoto + "%");
        SeekBar sbPhoto = new SeekBar(this);
        sbPhoto.setMax(50);
        sbPhoto.setProgress(Math.max(0, Math.min(50, curPhoto - 50)));
        sbPhoto.setOnSeekBarChangeListener(simpleSeek(p -> lblPhoto.setText("Oscuridad fotos: " + (50 + p) + "%")));

        TextView lblFeed = new TextView(this);
        lblFeed.setText("Avance final para cortar: " + curFeed + " pasos");
        SeekBar sbFeed = new SeekBar(this);
        sbFeed.setMax(120);
        sbFeed.setProgress(Math.max(0, Math.min(120, curFeed - 40)));
        sbFeed.setOnSeekBarChangeListener(simpleSeek(p -> lblFeed.setText("Avance final para cortar: " + (40 + p) + " pasos")));

        box.addView(lblDraw);
        box.addView(sbDraw);
        box.addView(lblPhoto);
        box.addView(sbPhoto);
        box.addView(lblFeed);
        box.addView(sbFeed);

        new AlertDialog.Builder(this)
                .setTitle("Ajustes avanzados")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    prefs.edit()
                            .putInt(KEY_ENERGY_DRAW, 50 + sbDraw.getProgress())
                            .putInt(KEY_ENERGY_PHOTO, 50 + sbPhoto.getProgress())
                            .putInt(KEY_FEED_END, 40 + sbFeed.getProgress())
                            .apply();
                    Toast.makeText(this, "Ajustes guardados", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Olvidar impresora", (d, w) -> {
                    prefs.edit().remove(KEY_MAC).remove(KEY_NAME).apply();
                    printer.disconnect();
                    Toast.makeText(this, "Impresora olvidada", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private interface IntConsumer { void accept(int val); }

    private SeekBar.OnSeekBarChangeListener simpleSeek(IntConsumer fn) {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { fn.accept(progress); }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        };
    }

    private void updateTabUI() {
        boolean img = (activeTab == TAB_IMAGEN);
        imagenContainer.setVisibility(img ? View.VISIBLE : View.GONE);
        pizarraContainer.setVisibility(img ? View.GONE : View.VISIBLE);

        tabImagen.setBackground(img ? roundRect(Color.WHITE, 9, 0, 0) : null);
        tabImagen.setTextColor(Color.parseColor(img ? "#111827" : "#6B7280"));
        tabPizarra.setBackground(!img ? roundRect(Color.WHITE, 9, 0, 0) : null);
        tabPizarra.setTextColor(Color.parseColor(!img ? "#111827" : "#6B7280"));
    }

    private void updateToolSelection(Button selected) {
        Button[] all = new Button[]{toolThin, toolThick, toolEraser};
        for (Button b : all) {
            boolean isSel = (b == selected);
            b.setBackground(roundRect(Color.parseColor(isSel ? "#111827" : "#F3F4F6"), 10, 0, 0));
            b.setTextColor(Color.parseColor(isSel ? "#FFFFFF" : "#111827"));
        }
    }

    private void updateCopiesUI() {
        copiesText.setText(String.valueOf(copies));
        btnPrint.setText(copies == 1 ? "Imprimir sticker" : "Imprimir " + copies + " stickers");
    }

    private void setPrintingState(boolean printing) {
        btnPrint.setEnabled(!printing);
        btnFeed.setEnabled(!printing);
        btnMinus.setEnabled(!printing);
        btnPlus.setEnabled(!printing);
        float alpha = printing ? 0.55f : 1f;
        btnPrint.setAlpha(alpha);
        btnFeed.setAlpha(alpha);
        if (!printing) {
            updateCopiesUI();
        }
    }

    // Callbacks de Pd01Printer
    @Override
    public void onConnectionChanged(boolean connected, String message, boolean isError) {
        statusPill.setText(message);
        if (connected) {
            statusPill.setBackground(roundRect(Color.parseColor("#E8F8EE"), 12, 0, 0));
            statusPill.setTextColor(Color.parseColor("#166534"));
        } else if (isError) {
            statusPill.setBackground(roundRect(Color.parseColor("#FEECEB"), 12, 0, 0));
            statusPill.setTextColor(Color.parseColor("#991B1B"));
        } else {
            statusPill.setBackground(roundRect(Color.parseColor("#F0F2F5"), 12, 0, 0));
            statusPill.setTextColor(Color.parseColor("#374151"));
        }
    }

    @Override
    public void onProgress(String status) {
        btnPrint.setText(status);
    }

    @Override
    public void onPrintFinished(boolean success, String message) {
        setPrintingState(false);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        if (printer.isConnected()) {
            statusPill.setText(success ? "¡Listo para cortar!" : message);
            statusPill.setBackground(roundRect(Color.parseColor(success ? "#E8F8EE" : "#FEECEB"), 12, 0, 0));
            statusPill.setTextColor(Color.parseColor(success ? "#166534" : "#991B1B"));
        }
    }

    // Utilidades de diseño
    private TextView buildTabButton(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(9), dp(8), dp(9));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private Button buildMiniToolButton(String label) {
        return buildStyledButton(label, "#F3F4F6", "#111827", 13, 38);
    }

    private Button buildStyledButton(String label, String bgHex, String fgHex, int sp, int heightDp) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor(fgHex));
        b.setBackground(roundRect(Color.parseColor(bgHex), 12, 0, 0));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(heightDp));
        b.setMinimumHeight(dp(heightDp));
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    private void addEqualChild(LinearLayout row, View child, int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(rightMarginDp);
        row.addView(child, lp);
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int strokePx, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
