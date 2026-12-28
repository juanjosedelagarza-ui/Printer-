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
import android.content.ActivityNotFoundException;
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
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements Pd01Printer.Listener, StickerCanvasView.OnChangeListener {

    private static final String PREFS = "pd01_prefs";
    private static final String KEY_MAC = "printer_mac";
    private static final String KEY_NAME = "printer_name";
    private static final String KEY_ENERGY_DRAW = "energy_draw";
    private static final String KEY_ENERGY_PHOTO = "energy_photo";
    private static final String KEY_FEED_END = "feed_end";

    private static final String KEY_API_KEY = "gemini_api_key";
    private static final String KEY_MODEL = "gemini_model";
    private static final String KEY_THINKING = "gemini_thinking";
    private static final String KEY_PIN = "parent_pin";
    private static final String KEY_WAND_LIMIT = "wand_daily_limit";
    private static final String KEY_WAND_DATE = "wand_date";
    private static final String KEY_WAND_USED = "wand_used";
    private static final String KEY_WAND_BONUS = "wand_bonus";
    private static final String KEY_PRINT_SIZE = "print_size_pct";

    private static final String DEFAULT_PIN = "1234";
    private static final int DEFAULT_WAND_LIMIT = 20;

    private static final int REQ_BLE_PERMS = 101;
    private static final int REQ_ENABLE_BT = 102;
    private static final int REQ_PICK_IMAGE = 103;
    private static final int REQ_VOICE = 104;

    private static final int SCREEN_HOME = 0;
    private static final int SCREEN_FOLDER = 1;
    private static final int SCREEN_EDITOR = 2;

    private static final String[] MODEL_OPTIONS = new String[]{
            "gemini-helium",
            "gemini-4-hydrogen",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite"
    };

    private static final String[] THINKING_OPTIONS = new String[]{
            "MINIMAL",
            "LOW"
    };

    private static final String[] AI_CHIPS = new String[]{
            "Ojos más grandes",
            "Más feliz",
            "Ponle un moño",
            "Ponle corona",
            "Más sencillo",
            "Quítale eso",
            "Sentado",
            "Con corazón",
            "Nombre: AMALIA"
    };

    private SharedPreferences prefs;
    private Pd01Printer printer;
    private CatalogRepository catalog;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(2);
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();
    private LruCache<String, Bitmap> thumbCache;

    // Top bar
    private TextView statusPill;

    // Screens
    private int currentScreen = SCREEN_HOME;
    private ScrollView homeScroll;
    private LinearLayout folderGridContainer;
    private Button btnContinueDraft;
    private EditText homeSearchInput;

    private LinearLayout folderContainer;
    private TextView folderTitleText;
    private EditText folderSearchInput;
    private TextView folderEmptyText;
    private GridView folderGridView;
    private CatalogGridAdapter gridAdapter;
    private String activeFolderId = null;
    private String activeFolderTitle = "";
    private boolean addingLayerMode = false;
    private List<CatalogRepository.Item> activeFolderAllItems = new ArrayList<>();
    private List<CatalogRepository.Item> activeFolderFiltered = new ArrayList<>();

    private ScrollView editorScroll;
    private StickerCanvasView canvasView;
    private Button btnUndo, btnRedo, btnFavCurrent;
    private Button toolMove, toolThin, toolThick, toolEraser;
    private HorizontalScrollView objToolsScroll;
    private Button objEditTextBtn;
    private TextView wandBadge, aiModeHint;
    private EditText aiPromptInput;
    private Button btnAiRun, btnPrintMain, btnFeedMain;

    private String currentCreationId = null;
    private String currentCreationTitle = "Mi sticker";
    private boolean aiBusy = false;
    private Runnable pendingDraftSave;
    private int printSizePct = 100;
    private int printCopies = 1;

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
        printSizePct = prefs.getInt(KEY_PRINT_SIZE, 100);
        printer = new Pd01Printer(this, this);
        catalog = new CatalogRepository(this, prefs);

        thumbCache = new LruCache<String, Bitmap>(160);

        buildUI();
        refreshHomeFolders();
        showScreen(SCREEN_HOME);
        updateEditorButtons();
        updateWandUI();

        // Cargar catálogo en segundo plano para respuesta instantánea
        thumbExecutor.execute(() -> {
            catalog.ensureCatalogLoaded();
            mainHandler.post(() -> {
                if (currentScreen == SCREEN_HOME) {
                    refreshHomeFolders();
                }
            });
        });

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
    protected void onPause() {
        super.onPause();
        saveDraftNow();
    }

    @Override
    protected void onDestroy() {
        stopBleScan();
        if (pendingDraftSave != null) {
            mainHandler.removeCallbacks(pendingDraftSave);
        }
        thumbExecutor.shutdownNow();
        aiExecutor.shutdownNow();
        if (printer != null) printer.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (currentScreen == SCREEN_FOLDER) {
            if (addingLayerMode) {
                addingLayerMode = false;
                showScreen(SCREEN_EDITOR);
            } else {
                showScreen(SCREEN_HOME);
            }
            return;
        }
        if (currentScreen == SCREEN_EDITOR) {
            saveDraftNow();
            showScreen(SCREEN_HOME);
            return;
        }
        super.onBackPressed();
    }

    // ==================== CONSTRUCCIÓN DE UI ====================

    private void buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F4F4F6"));

        // Barra superior fija
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setPadding(dp(14), dp(14), dp(14), dp(10));
        topBar.setBackgroundColor(Color.WHITE);
        topBar.setElevation(dp(3));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Stickers PD01");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#111827"));
        title.setOnLongClickListener(v -> {
            askPinThen(() -> showParentSettings());
            return true;
        });
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnParents = buildStyledButton("⚙ Papás", "#F3F4F6", "#374151", 12, 34);
        btnParents.setPadding(dp(10), 0, dp(10), 0);
        btnParents.setOnClickListener(v -> askPinThen(() -> showParentSettings()));
        titleRow.addView(btnParents, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));

        topBar.addView(titleRow, matchWrap());

        statusPill = new TextView(this);
        statusPill.setText("Toca aquí para conectar tu PD01");
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setPadding(dp(10), dp(7), dp(10), dp(7));
        statusPill.setBackground(roundRect(Color.parseColor("#F0F2F5"), 10, 0, 0));
        statusPill.setTextColor(Color.parseColor("#374151"));
        statusPill.setOnClickListener(v -> onConnectionPillClicked());
        LinearLayout.LayoutParams pillLp = matchWrap();
        pillLp.topMargin = dp(8);
        topBar.addView(statusPill, pillLp);

        root.addView(topBar, matchWrap());

        FrameLayout contentFrame = new FrameLayout(this);
        buildHomeScreen(contentFrame);
        buildFolderScreen(contentFrame);
        buildEditorScreen(contentFrame);
        root.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void buildHomeScreen(FrameLayout parent) {
        homeScroll = new ScrollView(this);
        homeScroll.setFillViewport(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(12), dp(14), dp(24));
        homeScroll.addView(col);

        // Buscador global
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        homeSearchInput = new EditText(this);
        homeSearchInput.setHint("Buscar dibujo (ej. perro, estrella, pastel)");
        homeSearchInput.setSingleLine(true);
        homeSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        homeSearchInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        homeSearchInput.setBackground(roundRect(Color.WHITE, 12, dp(1), Color.parseColor("#D1D5DB")));
        searchRow.addView(homeSearchInput, new LinearLayout.LayoutParams(0, dp(44), 1f));

        Button btnSearch = buildStyledButton("Buscar", "#111827", "#FFFFFF", 13, 44);
        btnSearch.setOnClickListener(v -> {
            String q = homeSearchInput.getText().toString().trim();
            if (q.isEmpty()) {
                Toast.makeText(this, "Escribe algo para buscar", Toast.LENGTH_SHORT).show();
                return;
            }
            openSearchResults(q);
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sLp.leftMargin = dp(8);
        searchRow.addView(btnSearch, sLp);
        col.addView(searchRow, matchWrap());

        // Acciones rápidas
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qrLp = matchWrap();
        qrLp.topMargin = dp(10);
        col.addView(quickRow, qrLp);

        Button btnNewAi = buildStyledButton("Crear con IA", "#2563EB", "#FFFFFF", 13, 46);
        btnNewAi.setOnClickListener(v -> {
            addingLayerMode = false;
            currentCreationId = null;
            currentCreationTitle = "Mi sticker";
            canvasView.loadFromJson("", true);
            updateEditorButtons();
            showScreen(SCREEN_EDITOR);
            aiPromptInput.requestFocus();
        });

        Button btnBlank = buildStyledButton("Lienzo vacío", "#111827", "#FFFFFF", 13, 46);
        btnBlank.setOnClickListener(v -> {
            addingLayerMode = false;
            currentCreationId = null;
            currentCreationTitle = "Mi sticker";
            canvasView.loadFromJson("", true);
            updateEditorButtons();
            showScreen(SCREEN_EDITOR);
        });

        Button btnPhoto = buildStyledButton("Foto", "#FFFFFF", "#111827", 13, 46);
        btnPhoto.setBackground(roundRect(Color.WHITE, 12, dp(1), Color.parseColor("#D1D5DB")));
        btnPhoto.setOnClickListener(v -> {
            addingLayerMode = false;
            openImagePicker();
        });

        addEqualChild(quickRow, btnNewAi, 6);
        addEqualChild(quickRow, btnBlank, 6);
        addEqualChild(quickRow, btnPhoto, 0);

        btnContinueDraft = buildStyledButton("Continuar mi último borrador", "#EEF2FF", "#1E3A8A", 13, 42);
        btnContinueDraft.setBackground(roundRect(Color.parseColor("#EEF2FF"), 12, dp(1), Color.parseColor("#93C5FD")));
        btnContinueDraft.setOnClickListener(v -> {
            String draft = catalog.loadDraft();
            if (draft != null && !draft.trim().isEmpty()) {
                currentCreationId = null;
                currentCreationTitle = "Mi sticker";
                canvasView.loadFromJson(draft, true);
                updateEditorButtons();
                showScreen(SCREEN_EDITOR);
            }
        });
        LinearLayout.LayoutParams dLp = matchWrap();
        dLp.topMargin = dp(8);
        col.addView(btnContinueDraft, dLp);

        TextView sectionLabel = new TextView(this);
        sectionLabel.setText("Carpetas");
        sectionLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        sectionLabel.setTypeface(Typeface.DEFAULT_BOLD);
        sectionLabel.setTextColor(Color.parseColor("#374151"));
        LinearLayout.LayoutParams slLp = matchWrap();
        slLp.topMargin = dp(14);
        slLp.bottomMargin = dp(6);
        col.addView(sectionLabel, slLp);

        folderGridContainer = new LinearLayout(this);
        folderGridContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(folderGridContainer, matchWrap());

        parent.addView(homeScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildFolderScreen(FrameLayout parent) {
        folderContainer = new LinearLayout(this);
        folderContainer.setOrientation(LinearLayout.VERTICAL);
        folderContainer.setPadding(dp(12), dp(10), dp(12), dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        Button btnBack = buildStyledButton("← Volver", "#E5E7EB", "#111827", 13, 38);
        btnBack.setOnClickListener(v -> {
            if (addingLayerMode) {
                addingLayerMode = false;
                showScreen(SCREEN_EDITOR);
            } else {
                showScreen(SCREEN_HOME);
            }
        });
        header.addView(btnBack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));

        folderTitleText = new TextView(this);
        folderTitleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        folderTitleText.setTypeface(Typeface.DEFAULT_BOLD);
        folderTitleText.setTextColor(Color.parseColor("#111827"));
        folderTitleText.setPadding(dp(10), 0, 0, 0);
        header.addView(folderTitleText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        folderContainer.addView(header, matchWrap());

        folderSearchInput = new EditText(this);
        folderSearchInput.setHint("Filtrar en esta carpeta...");
        folderSearchInput.setSingleLine(true);
        folderSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        folderSearchInput.setPadding(dp(12), dp(8), dp(12), dp(8));
        folderSearchInput.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        folderSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                applyFolderFilter(s == null ? "" : s.toString());
            }
        });
        LinearLayout.LayoutParams fSearchLp = matchWrap();
        fSearchLp.topMargin = dp(8);
        folderContainer.addView(folderSearchInput, fSearchLp);

        folderEmptyText = new TextView(this);
        folderEmptyText.setText("Todavía no hay dibujos aquí.");
        folderEmptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        folderEmptyText.setTextColor(Color.parseColor("#6B7280"));
        folderEmptyText.setGravity(Gravity.CENTER);
        folderEmptyText.setPadding(dp(16), dp(28), dp(16), dp(16));
        folderEmptyText.setVisibility(View.GONE);
        folderContainer.addView(folderEmptyText, matchWrap());

        folderGridView = new GridView(this);
        folderGridView.setNumColumns(3);
        folderGridView.setHorizontalSpacing(dp(8));
        folderGridView.setVerticalSpacing(dp(8));
        folderGridView.setPadding(0, dp(10), 0, dp(12));
        folderGridView.setClipToPadding(false);
        gridAdapter = new CatalogGridAdapter();
        folderGridView.setAdapter(gridAdapter);
        folderGridView.setOnItemClickListener((av, view, position, id) -> {
            if (position >= 0 && position < activeFolderFiltered.size()) {
                onCatalogItemSelected(activeFolderFiltered.get(position));
            }
        });
        folderGridView.setOnItemLongClickListener((av, view, position, id) -> {
            if (position >= 0 && position < activeFolderFiltered.size()) {
                CatalogRepository.Item item = activeFolderFiltered.get(position);
                if (item.isCreation) {
                    showCreationOptions(item);
                    return true;
                }
            }
            return false;
        });
        folderContainer.addView(folderGridView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        parent.addView(folderContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildEditorScreen(FrameLayout parent) {
        editorScroll = new ScrollView(this);
        editorScroll.setFillViewport(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(8), dp(12), dp(24));
        editorScroll.addView(col);

        // Barra superior del editor
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        Button btnHome = buildStyledButton("←", "#E5E7EB", "#111827", 15, 36);
        btnHome.setOnClickListener(v -> {
            saveDraftNow();
            showScreen(SCREEN_HOME);
        });
        bar.addView(btnHome, new LinearLayout.LayoutParams(dp(42), dp(36)));

        btnUndo = buildStyledButton("↩", "#FFFFFF", "#111827", 15, 36);
        btnUndo.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        btnUndo.setOnClickListener(v -> canvasView.undo());
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(42), dp(36));
        uLp.leftMargin = dp(5);
        bar.addView(btnUndo, uLp);

        btnRedo = buildStyledButton("↪", "#FFFFFF", "#111827", 15, 36);
        btnRedo.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        btnRedo.setOnClickListener(v -> canvasView.redo());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(42), dp(36));
        rLp.leftMargin = dp(5);
        bar.addView(btnRedo, rLp);

        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btnFavCurrent = buildStyledButton("☆", "#FFFFFF", "#111827", 16, 36);
        btnFavCurrent.setBackground(roundRect(Color.WHITE, 10, dp(1), Color.parseColor("#D1D5DB")));
        btnFavCurrent.setOnClickListener(v -> onToggleCurrentFavorite());
        bar.addView(btnFavCurrent, new LinearLayout.LayoutParams(dp(40), dp(36)));

        Button btnSave = buildStyledButton("Guardar", "#16A34A", "#FFFFFF", 12, 36);
        btnSave.setOnClickListener(v -> showSaveDialog());
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        svLp.leftMargin = dp(6);
        bar.addView(btnSave, svLp);

        Button btnClear = buildStyledButton("Limpiar", "#FEECEB", "#991B1B", 12, 36);
        btnClear.setOnClickListener(v -> {
            if (canvasView.isEmpty()) return;
            new AlertDialog.Builder(this)
                    .setTitle("¿Borrar el lienzo?")
                    .setMessage("Puedes recuperarlo con Deshacer.")
                    .setPositiveButton("Borrar", (d, w) -> canvasView.clearAll())
                    .setNegativeButton("Cancelar", null)
                    .show();
        });
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        clLp.leftMargin = dp(6);
        bar.addView(btnClear, clLp);
        col.addView(bar, matchWrap());

        // Lienzo interactivo por capas
        FrameLayout canvasWrap = new FrameLayout(this);
        canvasWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        canvasWrap.setBackground(roundRect(Color.parseColor("#D1D5DB"), 14, 0, 0));
        canvasView = new StickerCanvasView(this);
        canvasView.setOnChangeListener(this);
        canvasWrap.addView(canvasView, matchWrap());
        LinearLayout.LayoutParams cwLp = matchWrap();
        cwLp.topMargin = dp(8);
        col.addView(canvasWrap, cwLp);

        // Barra horizontal de herramientas principales
        HorizontalScrollView toolsScroll = new HorizontalScrollView(this);
        toolsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout toolsRow = new LinearLayout(this);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        toolsScroll.addView(toolsRow);

        toolMove = addToolChip(toolsRow, "Mover", v -> {
            canvasView.setToolMode(StickerCanvasView.MODE_SELECT);
            updateToolHighlight();
        });
        toolThin = addToolChip(toolsRow, "Pincel fino", v -> {
            canvasView.setToolMode(StickerCanvasView.MODE_BRUSH_THIN);
            updateToolHighlight();
        });
        toolThick = addToolChip(toolsRow, "Pincel grueso", v -> {
            canvasView.setToolMode(StickerCanvasView.MODE_BRUSH_THICK);
            updateToolHighlight();
        });
        toolEraser = addToolChip(toolsRow, "Goma", v -> {
            canvasView.setToolMode(StickerCanvasView.MODE_ERASER);
            updateToolHighlight();
        });
        addToolChip(toolsRow, "+ Texto", v -> showTextDialog(false));
        addToolChip(toolsRow, "+ Dibujo", v -> {
            addingLayerMode = true;
            showAddDrawingPicker();
        });
        addToolChip(toolsRow, "+ Foto", v -> {
            addingLayerMode = true;
            openImagePicker();
        });
        addToolChip(toolsRow, "Marco", v -> showFramePickerDialog());

        LinearLayout.LayoutParams tsLp = matchWrap();
        tsLp.topMargin = dp(8);
        col.addView(toolsScroll, tsLp);

        // Barra contextual para el objeto seleccionado
        objToolsScroll = new HorizontalScrollView(this);
        objToolsScroll.setHorizontalScrollBarEnabled(false);
        objToolsScroll.setVisibility(View.GONE);
        LinearLayout objRow = new LinearLayout(this);
        objRow.setOrientation(LinearLayout.HORIZONTAL);
        objRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        objRow.setBackground(roundRect(Color.parseColor("#EEF2FF"), 10, 0, 0));
        objToolsScroll.addView(objRow);

        addMiniAction(objRow, "−", v -> canvasView.scaleSelected(0.86f));
        addMiniAction(objRow, "+", v -> canvasView.scaleSelected(1.16f));
        addMiniAction(objRow, "↺", v -> canvasView.rotateSelected(-15f));
        addMiniAction(objRow, "↻", v -> canvasView.rotateSelected(15f));
        addMiniAction(objRow, "⇄", v -> canvasView.flipSelected());
        addMiniAction(objRow, "Al frente", v -> canvasView.bringSelectedForward());
        addMiniAction(objRow, "Atrás", v -> canvasView.sendSelectedBackward());
        objEditTextBtn = addMiniAction(objRow, "Editar texto", v -> showTextDialog(true));
        addMiniAction(objRow, "Duplicar", v -> canvasView.duplicateSelected());
        addMiniAction(objRow, "Quitar", v -> canvasView.deleteSelected());

        LinearLayout.LayoutParams osLp = matchWrap();
        osLp.topMargin = dp(6);
        col.addView(objToolsScroll, osLp);

        // Tarjeta de IA (SVG iterativo con Gemini Helium, SIN botón de imagen)
        LinearLayout aiCard = new LinearLayout(this);
        aiCard.setOrientation(LinearLayout.VERTICAL);
        aiCard.setPadding(dp(10), dp(10), dp(10), dp(10));
        aiCard.setBackground(roundRect(Color.WHITE, 14, dp(1), Color.parseColor("#E5E7EB")));
        LinearLayout.LayoutParams aiLp = matchWrap();
        aiLp.topMargin = dp(10);
        col.addView(aiCard, aiLp);

        LinearLayout aiHead = new LinearLayout(this);
        aiHead.setOrientation(LinearLayout.HORIZONTAL);
        aiHead.setGravity(Gravity.CENTER_VERTICAL);

        aiModeHint = new TextView(this);
        aiModeHint.setText("Varita mágica · Crear dibujo");
        aiModeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        aiModeHint.setTypeface(Typeface.DEFAULT_BOLD);
        aiModeHint.setTextColor(Color.parseColor("#1E3A8A"));
        aiHead.addView(aiModeHint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        wandBadge = new TextView(this);
        wandBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        wandBadge.setTypeface(Typeface.DEFAULT_BOLD);
        wandBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        wandBadge.setBackground(roundRect(Color.parseColor("#EEF2FF"), 999, 0, 0));
        wandBadge.setTextColor(Color.parseColor("#1E3A8A"));
        wandBadge.setOnClickListener(v -> showWandUnlockDialog());
        aiHead.addView(wandBadge);
        aiCard.addView(aiHead, matchWrap());

        // Chips rápidos tocables
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsScroll.addView(chipsRow);
        for (final String chip : AI_CHIPS) {
            Button cb = buildStyledButton(chip, "#F3F4F6", "#374151", 11, 30);
            cb.setPadding(dp(9), 0, dp(9), 0);
            cb.setOnClickListener(v -> {
                String cur = aiPromptInput.getText().toString().trim();
                if (cur.isEmpty()) {
                    aiPromptInput.setText(chip);
                } else {
                    aiPromptInput.setText(cur + ", " + chip.toLowerCase(Locale.ROOT));
                }
                aiPromptInput.setSelection(aiPromptInput.getText().length());
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
            cLp.rightMargin = dp(5);
            chipsRow.addView(cb, cLp);
        }
        LinearLayout.LayoutParams csLp = matchWrap();
        csLp.topMargin = dp(6);
        aiCard.addView(chipsScroll, csLp);

        LinearLayout aiInputRow = new LinearLayout(this);
        aiInputRow.setOrientation(LinearLayout.HORIZONTAL);
        aiInputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams airLp = matchWrap();
        airLp.topMargin = dp(8);
        aiCard.addView(aiInputRow, airLp);

        aiPromptInput = new EditText(this);
        aiPromptInput.setHint("Ej. Perrito con gorro o ojos más grandes");
        aiPromptInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        aiPromptInput.setSingleLine(true);
        aiPromptInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        aiPromptInput.setBackground(roundRect(Color.parseColor("#F9FAFB"), 10, dp(1), Color.parseColor("#D1D5DB")));
        aiInputRow.addView(aiPromptInput, new LinearLayout.LayoutParams(0, dp(42), 1f));

        Button btnMic = buildStyledButton("🎤", "#F3F4F6", "#111827", 15, 42);
        btnMic.setOnClickListener(v -> startVoiceDictation());
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        mLp.leftMargin = dp(5);
        aiInputRow.addView(btnMic, mLp);

        btnAiRun = buildStyledButton("Aplicar", "#2563EB", "#FFFFFF", 13, 42);
        btnAiRun.setOnClickListener(v -> onRunAiClicked());
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        arLp.leftMargin = dp(5);
        aiInputRow.addView(btnAiRun, arLp);

        // Botones de impresión
        LinearLayout printRow = new LinearLayout(this);
        printRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = matchWrap();
        prLp.topMargin = dp(12);
        col.addView(printRow, prLp);

        btnPrintMain = buildStyledButton("Imprimir sticker", "#2563EB", "#FFFFFF", 16, 52);
        btnPrintMain.setOnClickListener(v -> showPrintPreviewDialog());
        printRow.addView(btnPrintMain, new LinearLayout.LayoutParams(0, dp(52), 1f));

        btnFeedMain = buildStyledButton("Avanzar", "#E5E7EB", "#111827", 13, 52);
        btnFeedMain.setOnClickListener(v -> {
            if (!printer.isConnected()) {
                Toast.makeText(this, "Primero conecta la impresora", Toast.LENGTH_SHORT).show();
                ensureBleAndShowScanner();
                return;
            }
            setPrintingState(true);
            printer.feedPaper(80);
        });
        LinearLayout.LayoutParams fmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
        fmLp.leftMargin = dp(8);
        printRow.addView(btnFeedMain, fmLp);

        parent.addView(editorScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        updateToolHighlight();
    }

    // ==================== NAVEGACIÓN Y CARPETAS ====================

    private void showScreen(int screen) {
        currentScreen = screen;
        homeScroll.setVisibility(screen == SCREEN_HOME ? View.VISIBLE : View.GONE);
        folderContainer.setVisibility(screen == SCREEN_FOLDER ? View.VISIBLE : View.GONE);
        editorScroll.setVisibility(screen == SCREEN_EDITOR ? View.VISIBLE : View.GONE);

        if (screen == SCREEN_HOME) {
            refreshHomeFolders();
        } else if (screen == SCREEN_EDITOR) {
            updateEditorButtons();
            updateWandUI();
        }
    }

    private void refreshHomeFolders() {
        String draft = catalog.loadDraft();
        btnContinueDraft.setVisibility(draft != null && (draft.contains("\"layers\":[{") || draft.contains("\"strokes\":[{")) ? View.VISIBLE : View.GONE);

        folderGridContainer.removeAllViews();
        List<CatalogRepository.FolderDef> defs = CatalogRepository.ALL_FOLDERS;
        for (int i = 0; i < defs.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = matchWrap();
            rLp.bottomMargin = dp(8);

            View c1 = buildFolderCard(defs.get(i));
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp1.rightMargin = dp(4);
            row.addView(c1, lp1);

            if (i + 1 < defs.size()) {
                View c2 = buildFolderCard(defs.get(i + 1));
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp2.leftMargin = dp(4);
                row.addView(c2, lp2);
            } else {
                row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            }
            folderGridContainer.addView(row, rLp);
        }
    }

    private View buildFolderCard(final CatalogRepository.FolderDef def) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(14), dp(12), dp(14));
        int bg = def.special ? Color.parseColor("#EEF2FF") : Color.WHITE;
        int stroke = def.special ? Color.parseColor("#BFDBFE") : Color.parseColor("#E5E7EB");
        card.setBackground(roundRect(bg, 14, dp(1), stroke));
        card.setOnClickListener(v -> {
            addingLayerMode = false;
            openFolder(def.id, def.title);
        });

        TextView iconTv = new TextView(this);
        iconTv.setText(def.badge);
        iconTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        iconTv.setTextColor(def.special ? Color.parseColor("#1D4ED8") : Color.parseColor("#111827"));
        card.addView(iconTv);

        TextView titleTv = new TextView(this);
        titleTv.setText(def.title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(Color.parseColor("#111827"));
        titleTv.setMaxLines(2);
        LinearLayout.LayoutParams tLp = matchWrap();
        tLp.topMargin = dp(4);
        card.addView(titleTv, tLp);

        int count = catalog.getFolderCount(def.id);
        TextView cntTv = new TextView(this);
        cntTv.setText(count == 1 ? "1 dibujo" : count + " dibujos");
        cntTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        cntTv.setTextColor(Color.parseColor("#6B7280"));
        LinearLayout.LayoutParams cLp = matchWrap();
        cLp.topMargin = dp(2);
        card.addView(cntTv, cLp);

        return card;
    }

    private void openFolder(String folderId, String title) {
        activeFolderId = folderId;
        activeFolderTitle = title;
        folderTitleText.setText(title);
        folderSearchInput.setText("");
        activeFolderAllItems = catalog.getItemsForFolder(folderId);
        applyFolderFilter("");
        showScreen(SCREEN_FOLDER);
    }

    private void openSearchResults(String query) {
        activeFolderId = "search";
        activeFolderTitle = "Buscar: " + query;
        folderTitleText.setText(activeFolderTitle);
        folderSearchInput.setText("");
        activeFolderAllItems = catalog.search(query);
        applyFolderFilter("");
        showScreen(SCREEN_FOLDER);
    }

    private void applyFolderFilter(String query) {
        String norm = SafetyFilter.normalize(query);
        activeFolderFiltered = new ArrayList<>();
        if (norm.isEmpty()) {
            activeFolderFiltered.addAll(activeFolderAllItems);
        } else {
            String[] terms = norm.split(" ");
            for (CatalogRepository.Item it : activeFolderAllItems) {
                String hay = SafetyFilter.normalize(it.title + " " + it.tags);
                boolean ok = true;
                for (String t : terms) {
                    if (!t.isEmpty() && !hay.contains(t)) {
                        ok = false;
                        break;
                    }
                }
                if (ok) activeFolderFiltered.add(it);
            }
        }
        folderEmptyText.setVisibility(activeFolderFiltered.isEmpty() ? View.VISIBLE : View.GONE);
        gridAdapter.notifyDataSetChanged();
    }

    private void showAddDrawingPicker() {
        List<String> names = new ArrayList<>();
        final List<CatalogRepository.FolderDef> picks = new ArrayList<>();
        for (CatalogRepository.FolderDef d : CatalogRepository.ALL_FOLDERS) {
            if (CatalogRepository.FOLDER_LABELS.equals(d.id) || CatalogRepository.FOLDER_CREATIONS.equals(d.id)) continue;
            names.add(d.title);
            picks.add(d);
        }
        new AlertDialog.Builder(this)
                .setTitle("Agregar dibujo de...")
                .setItems(names.toArray(new String[0]), (dlg, which) -> {
                    CatalogRepository.FolderDef chosen = picks.get(which);
                    openFolder(chosen.id, chosen.title);
                })
                .setNegativeButton("Cancelar", (d, w) -> addingLayerMode = false)
                .show();
    }

    private void onCatalogItemSelected(CatalogRepository.Item item) {
        if (item.isLabelTemplate) {
            String json = catalog.buildLabelTemplateJson(item.templateKey);
            if (json != null) {
                addingLayerMode = false;
                currentCreationId = null;
                currentCreationTitle = item.title;
                canvasView.loadFromJson(json, true);
                showScreen(SCREEN_EDITOR);
            }
            return;
        }
        if (item.isCreation) {
            String json = catalog.loadCreationCanvasJson(item.id);
            if (json != null) {
                addingLayerMode = false;
                currentCreationId = item.id;
                currentCreationTitle = item.title;
                canvasView.loadFromJson(json, true);
                showScreen(SCREEN_EDITOR);
            }
            return;
        }

        // Starter o OpenMoji SVG
        String svg = catalog.readAssetSvg(item);
        if (svg == null) {
            Toast.makeText(this, "No se pudo abrir el dibujo", Toast.LENGTH_SHORT).show();
            return;
        }
        if (addingLayerMode) {
            addingLayerMode = false;
            canvasView.addSvgLayer(svg, false);
            showScreen(SCREEN_EDITOR);
        } else {
            currentCreationId = null; // Siempre copia nueva para no dañar el original
            currentCreationTitle = item.title;
            canvasView.loadFromJson("", true);
            canvasView.addSvgLayer(svg, false);
            showScreen(SCREEN_EDITOR);
        }
    }

    private void showCreationOptions(final CatalogRepository.Item item) {
        new AlertDialog.Builder(this)
                .setTitle(item.title)
                .setItems(new String[]{"Abrir", "Cambiar nombre", "Eliminar"}, (d, which) -> {
                    if (which == 0) {
                        onCatalogItemSelected(item);
                    } else if (which == 1) {
                        promptRenameCreation(item);
                    } else {
                        catalog.deleteCreation(item.id);
                        activeFolderAllItems = catalog.getItemsForFolder(activeFolderId);
                        applyFolderFilter(folderSearchInput.getText().toString());
                        Toast.makeText(this, "Eliminado", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cerrar", null)
                .show();
    }

    private void promptRenameCreation(final CatalogRepository.Item item) {
        final EditText et = new EditText(this);
        et.setText(item.title);
        FrameLayout wrap = paddedWrap(et);
        new AlertDialog.Builder(this)
                .setTitle("Cambiar nombre")
                .setView(wrap)
                .setPositiveButton("Guardar", (d, w) -> {
                    String next = et.getText().toString().trim();
                    if (next.isEmpty()) return;
                    String json = catalog.loadCreationCanvasJson(item.id);
                    Bitmap thumb = catalog.loadCreationThumbnail(item.id);
                    if (json != null) {
                        catalog.saveCreation(item.id, next, json, thumb);
                        activeFolderAllItems = catalog.getItemsForFolder(activeFolderId);
                        applyFolderFilter(folderSearchInput.getText().toString());
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private class CatalogGridAdapter extends BaseAdapter {
        @Override public int getCount() { return activeFolderFiltered.size(); }
        @Override public Object getItem(int position) { return activeFolderFiltered.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final CatalogRepository.Item item = activeFolderFiltered.get(position);
            LinearLayout card;
            ImageView iv;
            TextView titleTv;
            TextView favTv;

            if (convertView == null) {
                card = new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(6), dp(6), dp(6), dp(6));
                card.setBackground(roundRect(Color.WHITE, 12, dp(1), Color.parseColor("#E5E7EB")));

                FrameLayout imgBox = new FrameLayout(MainActivity.this);
                iv = new ImageView(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setBackgroundColor(Color.WHITE);
                imgBox.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(88)));

                favTv = new TextView(MainActivity.this);
                favTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                favTv.setPadding(dp(4), dp(2), dp(4), dp(2));
                FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
                imgBox.addView(favTv, fLp);
                card.addView(imgBox, matchWrap());

                titleTv = new TextView(MainActivity.this);
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                titleTv.setTextColor(Color.parseColor("#374151"));
                titleTv.setGravity(Gravity.CENTER);
                titleTv.setMaxLines(2);
                LinearLayout.LayoutParams tLp = matchWrap();
                tLp.topMargin = dp(4);
                card.addView(titleTv, tLp);

                card.setTag(new View[]{iv, titleTv, favTv});
            } else {
                card = (LinearLayout) convertView;
                View[] refs = (View[]) card.getTag();
                iv = (ImageView) refs[0];
                titleTv = (TextView) refs[1];
                favTv = (TextView) refs[2];
            }

            titleTv.setText(item.title);
            final boolean fav = catalog.isFavorite(item.id);
            favTv.setText(fav ? "★" : "☆");
            favTv.setTextColor(fav ? Color.parseColor("#D97706") : Color.parseColor("#9CA3AF"));
            final TextView finalFavTv = favTv;
            finalFavTv.setOnClickListener(v -> {
                boolean now = catalog.toggleFavorite(item.id);
                finalFavTv.setText(now ? "★" : "☆");
                finalFavTv.setTextColor(now ? Color.parseColor("#D97706") : Color.parseColor("#9CA3AF"));
                if (CatalogRepository.FOLDER_FAVORITES.equals(activeFolderId)) {
                    activeFolderAllItems = catalog.getItemsForFolder(activeFolderId);
                    applyFolderFilter(folderSearchInput.getText().toString());
                }
            });

            iv.setTag(item.id);
            Bitmap cached = thumbCache.get(item.id);
            if (cached != null && !cached.isRecycled()) {
                iv.setImageBitmap(cached);
            } else {
                iv.setImageBitmap(null);
                final ImageView targetIv = iv;
                thumbExecutor.execute(() -> {
                    Bitmap bmp = renderThumbnailForItem(item);
                    if (bmp != null) {
                        thumbCache.put(item.id, bmp);
                        mainHandler.post(() -> {
                            if (item.id.equals(targetIv.getTag())) {
                                targetIv.setImageBitmap(bmp);
                            }
                        });
                    }
                });
            }
            return card;
        }
    }

    private Bitmap renderThumbnailForItem(CatalogRepository.Item item) {
        if (item.isCreation) {
            return catalog.loadCreationThumbnail(item.id);
        }
        if (item.isLabelTemplate) {
            String json = catalog.buildLabelTemplateJson(item.templateKey);
            if (json == null) return null;
            return StickerCanvasView.renderJsonThumbnail(json, 180);
        }
        String svg = catalog.readAssetSvg(item);
        return svg != null ? StickerCanvasView.renderSvgToBitmap(svg, 160) : null;
    }

    // ==================== CALLBACKS DEL LIENZO ====================

    @Override
    public void onCanvasChanged() {
        updateEditorButtons();
        scheduleDraftSave();
    }

    @Override
    public void onSelectionChanged(int layerType, String textValue) {
        boolean showObj = (layerType >= 0 && canvasView.getToolMode() == StickerCanvasView.MODE_SELECT);
        objToolsScroll.setVisibility(showObj ? View.VISIBLE : View.GONE);
        objEditTextBtn.setVisibility(layerType == StickerCanvasView.LAYER_TEXT ? View.VISIBLE : View.GONE);
        updateAiHint();
    }

    private void updateEditorButtons() {
        btnUndo.setEnabled(canvasView.canUndo());
        btnUndo.setAlpha(canvasView.canUndo() ? 1f : 0.4f);
        btnRedo.setEnabled(canvasView.canRedo());
        btnRedo.setAlpha(canvasView.canRedo() ? 1f : 0.4f);

        boolean fav = currentCreationId != null && catalog.isFavorite(currentCreationId);
        btnFavCurrent.setText(fav ? "★" : "☆");
        btnFavCurrent.setTextColor(fav ? Color.parseColor("#D97706") : Color.parseColor("#111827"));
        updateAiHint();
    }

    private void updateAiHint() {
        String existing = canvasView.getSelectedSvgCode();
        if (existing != null && !existing.isEmpty()) {
            aiModeHint.setText("Varita mágica · Editar dibujo actual");
        } else {
            aiModeHint.setText("Varita mágica · Crear dibujo nuevo");
        }
    }

    private void updateToolHighlight() {
        int m = canvasView.getToolMode();
        Button[] all = new Button[]{toolMove, toolThin, toolThick, toolEraser};
        int[] modes = new int[]{
                StickerCanvasView.MODE_SELECT,
                StickerCanvasView.MODE_BRUSH_THIN,
                StickerCanvasView.MODE_BRUSH_THICK,
                StickerCanvasView.MODE_ERASER
        };
        for (int i = 0; i < all.length; i++) {
            boolean sel = (m == modes[i]);
            all[i].setBackground(roundRect(Color.parseColor(sel ? "#111827" : "#F3F4F6"), 10, 0, 0));
            all[i].setTextColor(Color.parseColor(sel ? "#FFFFFF" : "#111827"));
        }
        onSelectionChanged(canvasView.getSelectedLayerType(), canvasView.getSelectedText());
    }

    private void scheduleDraftSave() {
        if (pendingDraftSave != null) mainHandler.removeCallbacks(pendingDraftSave);
        pendingDraftSave = this::saveDraftNow;
        mainHandler.postDelayed(pendingDraftSave, 700);
    }

    private void saveDraftNow() {
        if (canvasView != null && !canvasView.isEmpty()) {
            catalog.saveDraft(canvasView.toJson());
        }
    }

    // ==================== DIÁLOGOS DE EDICIÓN ====================

    private void showTextDialog(final boolean editingExisting) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));

        final EditText input = new EditText(this);
        input.setHint("Ej. AMALIA o ¡Hola!");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (editingExisting && canvasView.getSelectedText() != null) {
            input.setText(canvasView.getSelectedText());
            input.setSelection(input.getText().length());
        }
        box.addView(input, matchWrap());

        TextView styleLbl = new TextView(this);
        styleLbl.setText("Estilo del texto");
        styleLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        styleLbl.setTextColor(Color.parseColor("#6B7280"));
        LinearLayout.LayoutParams slLp = matchWrap();
        slLp.topMargin = dp(10);
        box.addView(styleLbl, slLp);

        final Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Normal (negro)", "Con contorno blanco", "Etiqueta negra (letras blancas)"});
        spinner.setAdapter(adapter);
        if (editingExisting) {
            spinner.setSelection(canvasView.getSelectedTextStyle());
        }
        box.addView(spinner, matchWrap());

        new AlertDialog.Builder(this)
                .setTitle(editingExisting ? "Editar texto" : "Agregar texto")
                .setView(box)
                .setPositiveButton("Listo", (d, w) -> {
                    String txt = input.getText().toString().trim();
                    if (txt.isEmpty()) return;
                    if (!SafetyFilter.isSafeText(txt)) {
                        Toast.makeText(this, "Mejor escribamos otro mensaje bonito.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int st = spinner.getSelectedItemPosition();
                    if (editingExisting) {
                        canvasView.updateSelectedText(txt, st);
                    } else {
                        canvasView.addTextLayer(txt, st);
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void showFramePickerDialog() {
        final String[] labels = new String[]{
                "Sin marco",
                "Cuadrado punteado (recorte)",
                "Círculo punteado (recorte)",
                "Nube punteada (recorte)",
                "Estrella punteada (recorte)",
                "Borde sólido grueso (etiqueta)"
        };
        final String[] keys = new String[]{
                StickerCanvasView.FRAME_NONE,
                StickerCanvasView.FRAME_ROUND_DASHED,
                StickerCanvasView.FRAME_CIRCLE_DASHED,
                StickerCanvasView.FRAME_CLOUD_DASHED,
                StickerCanvasView.FRAME_STAR_DASHED,
                StickerCanvasView.FRAME_ROUND_SOLID
        };
        new AlertDialog.Builder(this)
                .setTitle("Elige un marco")
                .setItems(labels, (d, which) -> canvasView.setFrameType(keys[which]))
                .setNegativeButton("Cerrar", null)
                .show();
    }

    private void showSaveDialog() {
        if (canvasView.isEmpty()) {
            Toast.makeText(this, "Primero crea o agrega algo al lienzo", Toast.LENGTH_SHORT).show();
            return;
        }
        final EditText input = new EditText(this);
        input.setText(currentCreationTitle);
        input.setSelection(input.getText().length());
        FrameLayout wrap = paddedWrap(input);

        new AlertDialog.Builder(this)
                .setTitle("Guardar en Mis creaciones")
                .setView(wrap)
                .setPositiveButton("Guardar", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "Mi sticker";
                    Bitmap thumb = canvasView.exportBitmap(200);
                    String savedId = catalog.saveCreation(currentCreationId, name, canvasView.toJson(), thumb);
                    if (savedId != null) {
                        currentCreationId = savedId;
                        currentCreationTitle = name;
                        thumbCache.remove(savedId);
                        updateEditorButtons();
                        Toast.makeText(this, "Guardado en Mis creaciones", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "No se pudo guardar", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void onToggleCurrentFavorite() {
        if (currentCreationId == null) {
            Toast.makeText(this, "Primero guarda tu sticker para marcarlo como favorito", Toast.LENGTH_SHORT).show();
            showSaveDialog();
            return;
        }
        boolean now = catalog.toggleFavorite(currentCreationId);
        updateEditorButtons();
        Toast.makeText(this, now ? "Agregado a Favoritos" : "Quitado de Favoritos", Toast.LENGTH_SHORT).show();
    }

    // ==================== IA + VARITAS DIARIAS ====================

    private String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private void ensureWandDay() {
        String today = todayKey();
        if (!today.equals(prefs.getString(KEY_WAND_DATE, ""))) {
            prefs.edit()
                    .putString(KEY_WAND_DATE, today)
                    .putInt(KEY_WAND_USED, 0)
                    .putInt(KEY_WAND_BONUS, 0)
                    .apply();
        }
    }

    private int getRemainingWands() {
        ensureWandDay();
        int limit = prefs.getInt(KEY_WAND_LIMIT, DEFAULT_WAND_LIMIT);
        int bonus = prefs.getInt(KEY_WAND_BONUS, 0);
        int used = prefs.getInt(KEY_WAND_USED, 0);
        return Math.max(0, limit + bonus - used);
    }

    private void consumeOneWand() {
        ensureWandDay();
        int used = prefs.getInt(KEY_WAND_USED, 0);
        prefs.edit().putInt(KEY_WAND_USED, used + 1).apply();
        updateWandUI();
    }

    private void updateWandUI() {
        int rem = getRemainingWands();
        int total = prefs.getInt(KEY_WAND_LIMIT, DEFAULT_WAND_LIMIT) + prefs.getInt(KEY_WAND_BONUS, 0);
        wandBadge.setText("Varitas: " + rem + "/" + total);
        wandBadge.setBackground(roundRect(
                Color.parseColor(rem > 0 ? "#EEF2FF" : "#FEECEB"), 999, 0, 0));
        wandBadge.setTextColor(Color.parseColor(rem > 0 ? "#1E3A8A" : "#991B1B"));
    }

    private void showWandUnlockDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Varitas mágicas")
                .setMessage("Te quedan " + getRemainingWands() + " varitas hoy.\nSi quieres más, un adulto puede desbloquear +5 con el PIN.")
                .setPositiveButton("Desbloquear +5 (PIN)", (d, w) -> askPinThen(() -> {
                    ensureWandDay();
                    int bonus = prefs.getInt(KEY_WAND_BONUS, 0);
                    prefs.edit().putInt(KEY_WAND_BONUS, bonus + 5).apply();
                    updateWandUI();
                    Toast.makeText(this, "¡Listo! +5 varitas para hoy", Toast.LENGTH_SHORT).show();
                }))
                .setNegativeButton("Cerrar", null)
                .show();
    }

    private void startVoiceDictation() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Di qué dibujo o cambio quieres");
            startActivityForResult(intent, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Usa el micrófono del teclado para dictar", Toast.LENGTH_SHORT).show();
        }
    }

    private void onRunAiClicked() {
        if (aiBusy) return;
        final String prompt = aiPromptInput.getText().toString().trim();
        if (prompt.isEmpty()) {
            Toast.makeText(this, "Escribe o dicta qué quieres dibujar", Toast.LENGTH_SHORT).show();
            return;
        }
        String localBlock = SafetyFilter.checkPrompt(prompt);
        if (localBlock != null) {
            new AlertDialog.Builder(this)
                    .setTitle("Probemos otra idea")
                    .setMessage(localBlock)
                    .setPositiveButton("Entendido", null)
                    .show();
            return;
        }
        if (getRemainingWands() <= 0) {
            showWandUnlockDialog();
            return;
        }
        final String apiKey = prefs.getString(KEY_API_KEY, "").trim();
        if (apiKey.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Falta configurar la IA")
                    .setMessage("Un adulto debe pegar la API key de Gemini en Ajustes para papás (botón ⚙ arriba).")
                    .setPositiveButton("Abrir Ajustes", (d, w) -> askPinThen(() -> showParentSettings()))
                    .setNegativeButton("Cerrar", null)
                    .show();
            return;
        }

        final String model = prefs.getString(KEY_MODEL, GeminiClient.DEFAULT_MODEL);
        final String thinking = prefs.getString(KEY_THINKING, GeminiClient.DEFAULT_THINKING);
        final String previousSvg = canvasView.getSelectedSvgCode();

        aiBusy = true;
        btnAiRun.setEnabled(false);
        btnAiRun.setText("...");

        aiExecutor.execute(() -> {
            final GeminiClient.Result res = GeminiClient.generateOrEditSvg(
                    apiKey, model, thinking, prompt, previousSvg);
            mainHandler.post(() -> {
                aiBusy = false;
                btnAiRun.setEnabled(true);
                btnAiRun.setText("Aplicar");

                if (res.ok && res.svg != null) {
                    if (StickerCanvasView.parseSvgSafe(res.svg) == null) {
                        Toast.makeText(this, "El dibujo salió incompleto, intenta de nuevo", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    canvasView.addSvgLayer(res.svg, previousSvg != null && !previousSvg.isEmpty());
                    aiPromptInput.setText("");
                    consumeOneWand();
                    Toast.makeText(this, "¡Listo! Si quieres cambiar algo, pídelo abajo", Toast.LENGTH_SHORT).show();
                } else if (res.blocked) {
                    new AlertDialog.Builder(this)
                            .setTitle("Probemos otra idea")
                            .setMessage(res.message)
                            .setPositiveButton("Entendido", null)
                            .show();
                } else {
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    // ==================== IMPRESIÓN Y VISTA PREVIA ====================

    private void showPrintPreviewDialog() {
        if (printer.isBusy()) return;
        if (canvasView.isEmpty()) {
            Toast.makeText(this, "Primero agrega un dibujo o texto", Toast.LENGTH_SHORT).show();
            return;
        }

        final Bitmap raw = canvasView.exportBitmap(512);
        final boolean hasPhoto = canvasView.hasPhotoLayer();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(8));

        final ImageView previewIv = new ImageView(this);
        previewIv.setAdjustViewBounds(true);
        previewIv.setMaxHeight(dp(260));
        previewIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewIv.setBackgroundColor(Color.WHITE);
        FrameLayout pvWrap = new FrameLayout(this);
        pvWrap.setPadding(dp(4), dp(4), dp(4), dp(4));
        pvWrap.setBackground(roundRect(Color.parseColor("#E5E7EB"), 10, 0, 0));
        pvWrap.addView(previewIv, matchWrap());
        box.addView(pvWrap, matchWrap());

        final TextView modeTv = new TextView(this);
        modeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        modeTv.setTextColor(Color.parseColor("#4B5563"));
        modeTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mtLp = matchWrap();
        mtLp.topMargin = dp(6);
        box.addView(modeTv, mtLp);

        // Tamaño: Chico / Mediano / Grande
        TextView szLbl = new TextView(this);
        szLbl.setText("Tamaño");
        szLbl.setTypeface(Typeface.DEFAULT_BOLD);
        szLbl.setTextColor(Color.parseColor("#111827"));
        LinearLayout.LayoutParams szLp = matchWrap();
        szLp.topMargin = dp(10);
        box.addView(szLbl, szLp);

        LinearLayout szRow = new LinearLayout(this);
        szRow.setOrientation(LinearLayout.HORIZONTAL);
        final Button bSmall = buildStyledButton("Chico", "#F3F4F6", "#111827", 13, 38);
        final Button bMed = buildStyledButton("Mediano", "#F3F4F6", "#111827", 13, 38);
        final Button bLarge = buildStyledButton("Grande", "#F3F4F6", "#111827", 13, 38);
        addEqualChild(szRow, bSmall, 6);
        addEqualChild(szRow, bMed, 6);
        addEqualChild(szRow, bLarge, 0);
        LinearLayout.LayoutParams srLp = matchWrap();
        srLp.topMargin = dp(4);
        box.addView(szRow, srLp);

        // Copias
        LinearLayout copRow = new LinearLayout(this);
        copRow.setOrientation(LinearLayout.HORIZONTAL);
        copRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crLp = matchWrap();
        crLp.topMargin = dp(10);
        box.addView(copRow, crLp);

        TextView copLbl = new TextView(this);
        copLbl.setText("Copias");
        copLbl.setTypeface(Typeface.DEFAULT_BOLD);
        copLbl.setTextColor(Color.parseColor("#111827"));
        copRow.addView(copLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button bMin = buildStyledButton("−", "#FFFFFF", "#111827", 18, 38);
        bMin.setBackground(roundRect(Color.WHITE, 8, dp(1), Color.parseColor("#D1D5DB")));
        final TextView copVal = new TextView(this);
        copVal.setText(String.valueOf(printCopies));
        copVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        copVal.setTypeface(Typeface.DEFAULT_BOLD);
        copVal.setGravity(Gravity.CENTER);
        Button bPlus = buildStyledButton("+", "#FFFFFF", "#111827", 18, 38);
        bPlus.setBackground(roundRect(Color.WHITE, 8, dp(1), Color.parseColor("#D1D5DB")));
        copRow.addView(bMin, new LinearLayout.LayoutParams(dp(42), dp(38)));
        copRow.addView(copVal, new LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT));
        copRow.addView(bPlus, new LinearLayout.LayoutParams(dp(42), dp(38)));

        final ImageProcessor.Result[] holder = new ImageProcessor.Result[1];
        final Runnable refreshPreview = () -> {
            ImageProcessor.Result res = ImageProcessor.process(raw, true, hasPhoto, printSizePct);
            holder[0] = res;
            previewIv.setImageBitmap(res.bitmap);
            modeTv.setText(res.label);

            int[] vals = new int[]{55, 80, 100};
            Button[] btns = new Button[]{bSmall, bMed, bLarge};
            for (int i = 0; i < 3; i++) {
                boolean sel = (printSizePct == vals[i]);
                btns[i].setBackground(roundRect(Color.parseColor(sel ? "#111827" : "#F3F4F6"), 10, 0, 0));
                btns[i].setTextColor(Color.parseColor(sel ? "#FFFFFF" : "#111827"));
            }
        };

        bSmall.setOnClickListener(v -> { printSizePct = 55; refreshPreview.run(); });
        bMed.setOnClickListener(v -> { printSizePct = 80; refreshPreview.run(); });
        bLarge.setOnClickListener(v -> { printSizePct = 100; refreshPreview.run(); });
        bMin.setOnClickListener(v -> {
            if (printCopies > 1) { printCopies--; copVal.setText(String.valueOf(printCopies)); }
        });
        bPlus.setOnClickListener(v -> {
            if (printCopies < 10) { printCopies++; copVal.setText(String.valueOf(printCopies)); }
        });
        refreshPreview.run();

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Vista previa PD01")
                .setView(box)
                .setPositiveButton("Imprimir", (d, w) -> {
                    prefs.edit().putInt(KEY_PRINT_SIZE, printSizePct).apply();
                    ImageProcessor.Result job = holder[0];
                    if (job == null || job.isBlank) {
                        Toast.makeText(this, "El lienzo está vacío", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!printer.isConnected()) {
                        Toast.makeText(this, "Conecta tu PD01 primero", Toast.LENGTH_SHORT).show();
                        ensureBleAndShowScanner();
                        return;
                    }
                    int energyDraw = prefs.getInt(KEY_ENERGY_DRAW, 95);
                    int energyPhoto = prefs.getInt(KEY_ENERGY_PHOTO, 80);
                    int endFeed = prefs.getInt(KEY_FEED_END, 100);
                    int energy = job.isPhoto ? energyPhoto : energyDraw;
                    setPrintingState(true);
                    printer.printBitmap(job.bitmap, job.mode, energy, printCopies, endFeed);
                })
                .setNegativeButton("Cancelar", null)
                .create();
        dialog.setOnDismissListener(d -> raw.recycle());
        dialog.show();
    }

    // ==================== CONTROL PARENTAL Y AJUSTES ====================

    private void askPinThen(final Runnable onSuccess) {
        final String currentPin = prefs.getString(KEY_PIN, DEFAULT_PIN);
        final EditText pinInput = new EditText(this);
        pinInput.setHint("PIN parental (inicio: 1234)");
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        FrameLayout wrap = paddedWrap(pinInput);

        new AlertDialog.Builder(this)
                .setTitle("Solo papás")
                .setView(wrap)
                .setPositiveButton("Entrar", (d, w) -> {
                    if (currentPin.equals(pinInput.getText().toString().trim())) {
                        onSuccess.run();
                    } else {
                        Toast.makeText(this, "PIN incorrecto", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void showParentSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));
        sv.addView(box);

        // API key
        TextView lblKey = new TextView(this);
        lblKey.setText("API Key de Gemini (solo en esta tablet):");
        lblKey.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(lblKey);

        final EditText keyInput = new EditText(this);
        keyInput.setHint("AIza...");
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setText(prefs.getString(KEY_API_KEY, ""));
        box.addView(keyInput, matchWrap());

        // Modelo
        TextView lblModel = new TextView(this);
        lblModel.setText("Modelo de IA:");
        lblModel.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lmLp = matchWrap();
        lmLp.topMargin = dp(10);
        box.addView(lblModel, lmLp);

        final Spinner modelSpinner = new Spinner(this);
        modelSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, MODEL_OPTIONS));
        String curModel = prefs.getString(KEY_MODEL, GeminiClient.DEFAULT_MODEL);
        int mIdx = Arrays.asList(MODEL_OPTIONS).indexOf(curModel);
        modelSpinner.setSelection(Math.max(0, mIdx));
        box.addView(modelSpinner, matchWrap());

        // Thinking
        TextView lblThink = new TextView(this);
        lblThink.setText("Nivel de thinking:");
        lblThink.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams ltLp = matchWrap();
        ltLp.topMargin = dp(10);
        box.addView(lblThink, ltLp);

        final Spinner thinkSpinner = new Spinner(this);
        thinkSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, THINKING_OPTIONS));
        String curThink = prefs.getString(KEY_THINKING, GeminiClient.DEFAULT_THINKING);
        int tIdx = Arrays.asList(THINKING_OPTIONS).indexOf(curThink);
        thinkSpinner.setSelection(Math.max(0, tIdx));
        box.addView(thinkSpinner, matchWrap());

        // Tope diario de varitas
        final int curLimit = prefs.getInt(KEY_WAND_LIMIT, DEFAULT_WAND_LIMIT);
        final TextView lblWands = new TextView(this);
        lblWands.setText("Varitas mágicas por día: " + curLimit);
        lblWands.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lwLp = matchWrap();
        lwLp.topMargin = dp(12);
        box.addView(lblWands, lwLp);

        final SeekBar sbWands = new SeekBar(this);
        sbWands.setMax(59);
        sbWands.setProgress(Math.max(0, Math.min(59, curLimit - 1)));
        sbWands.setOnSeekBarChangeListener(simpleSeek(p -> lblWands.setText("Varitas mágicas por día: " + (1 + p))));
        box.addView(sbWands, matchWrap());

        Button btnResetWands = buildStyledButton("Reiniciar contador de hoy", "#EEF2FF", "#1E3A8A", 12, 36);
        btnResetWands.setOnClickListener(v -> {
            prefs.edit().putString(KEY_WAND_DATE, todayKey()).putInt(KEY_WAND_USED, 0).putInt(KEY_WAND_BONUS, 0).apply();
            updateWandUI();
            Toast.makeText(this, "Contador de varitas reiniciado", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rwLp = matchWrap();
        rwLp.topMargin = dp(6);
        box.addView(btnResetWands, rwLp);

        // Cambiar PIN
        TextView lblPin = new TextView(this);
        lblPin.setText("Cambiar PIN parental (opcional):");
        lblPin.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lpLp = matchWrap();
        lpLp.topMargin = dp(12);
        box.addView(lblPin, lpLp);

        final EditText newPinInput = new EditText(this);
        newPinInput.setHint("Dejar vacío para conservar el actual");
        newPinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        box.addView(newPinInput, matchWrap());

        // Ajustes térmicos PD01
        int curDraw = prefs.getInt(KEY_ENERGY_DRAW, 95);
        int curPhoto = prefs.getInt(KEY_ENERGY_PHOTO, 80);
        int curFeed = prefs.getInt(KEY_FEED_END, 100);

        final TextView lblDraw = new TextView(this);
        lblDraw.setText("Oscuridad dibujos: " + curDraw + "%");
        LinearLayout.LayoutParams ldLp = matchWrap();
        ldLp.topMargin = dp(14);
        box.addView(lblDraw, ldLp);
        final SeekBar sbDraw = new SeekBar(this);
        sbDraw.setMax(50);
        sbDraw.setProgress(Math.max(0, Math.min(50, curDraw - 50)));
        sbDraw.setOnSeekBarChangeListener(simpleSeek(p -> lblDraw.setText("Oscuridad dibujos: " + (50 + p) + "%")));
        box.addView(sbDraw, matchWrap());

        final TextView lblPhoto = new TextView(this);
        lblPhoto.setText("Oscuridad fotos: " + curPhoto + "%");
        box.addView(lblPhoto, matchWrap());
        final SeekBar sbPhoto = new SeekBar(this);
        sbPhoto.setMax(50);
        sbPhoto.setProgress(Math.max(0, Math.min(50, curPhoto - 50)));
        sbPhoto.setOnSeekBarChangeListener(simpleSeek(p -> lblPhoto.setText("Oscuridad fotos: " + (50 + p) + "%")));
        box.addView(sbPhoto, matchWrap());

        final TextView lblFeed = new TextView(this);
        lblFeed.setText("Avance final para cortar: " + curFeed + " pasos");
        box.addView(lblFeed, matchWrap());
        final SeekBar sbFeed = new SeekBar(this);
        sbFeed.setMax(120);
        sbFeed.setProgress(Math.max(0, Math.min(120, curFeed - 40)));
        sbFeed.setOnSeekBarChangeListener(simpleSeek(p -> lblFeed.setText("Avance final para cortar: " + (40 + p) + " pasos")));
        box.addView(sbFeed, matchWrap());

        new AlertDialog.Builder(this)
                .setTitle("Ajustes para papás")
                .setView(sv)
                .setPositiveButton("Guardar", (d, w) -> {
                    SharedPreferences.Editor ed = prefs.edit()
                            .putString(KEY_API_KEY, keyInput.getText().toString().trim())
                            .putString(KEY_MODEL, MODEL_OPTIONS[modelSpinner.getSelectedItemPosition()])
                            .putString(KEY_THINKING, THINKING_OPTIONS[thinkSpinner.getSelectedItemPosition()])
                            .putInt(KEY_WAND_LIMIT, 1 + sbWands.getProgress())
                            .putInt(KEY_ENERGY_DRAW, 50 + sbDraw.getProgress())
                            .putInt(KEY_ENERGY_PHOTO, 50 + sbPhoto.getProgress())
                            .putInt(KEY_FEED_END, 40 + sbFeed.getProgress());
                    String np = newPinInput.getText().toString().trim();
                    if (!np.isEmpty()) {
                        if (np.length() >= 4) {
                            ed.putString(KEY_PIN, np);
                        } else {
                            Toast.makeText(this, "El PIN debe tener al menos 4 números (se conservó el anterior)", Toast.LENGTH_LONG).show();
                        }
                    }
                    ed.apply();
                    updateWandUI();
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

    // ==================== IMÁGENES ENTRANTES / COMPARTIR ====================

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String type = intent.getType();
        if (Intent.ACTION_SEND.equals(action) && type != null && type.startsWith("image/")) {
            Uri uri = extractSharedUri(intent);
            if (uri != null) {
                loadImageFromUri(uri, false);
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

    private void loadImageFromUri(final Uri uri, final boolean addAsLayer) {
        thumbExecutor.execute(() -> {
            try {
                final Bitmap raw = ImageProcessor.decodeFromUri(getContentResolver(), uri);
                mainHandler.post(() -> {
                    if (!addAsLayer) {
                        currentCreationId = null;
                        currentCreationTitle = "Foto sticker";
                        canvasView.loadFromJson("", true);
                    }
                    canvasView.addPhotoLayer(raw);
                    raw.recycle();
                    showScreen(SCREEN_EDITOR);
                    Toast.makeText(this, "Imagen agregada al lienzo", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() ->
                        Toast.makeText(this, "No se pudo abrir la imagen", Toast.LENGTH_SHORT).show());
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadImageFromUri(data.getData(), addingLayerMode);
            addingLayerMode = false;
        } else if (requestCode == REQ_ENABLE_BT && resultCode == RESULT_OK && pendingConnectDialog) {
            pendingConnectDialog = false;
            showDevicePicker();
        } else if (requestCode == REQ_VOICE && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                aiPromptInput.setText(matches.get(0));
                aiPromptInput.setSelection(aiPromptInput.getText().length());
            }
        }
    }

    // ==================== BLUETOOTH PD01 ====================

    private void onConnectionPillClicked() {
        if (printer.isBusy()) return;
        if (printer.isConnected()) {
            new AlertDialog.Builder(this)
                    .setTitle("Impresora conectada")
                    .setItems(new String[]{"Buscar otra impresora", "Desconectar"}, (d, which) -> {
                        if (which == 0) ensureBleAndShowScanner();
                        else printer.disconnect();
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
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_BLE_PERMS);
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
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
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
                String upper = safeName.toUpperCase(Locale.ROOT);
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

    private void setPrintingState(boolean printing) {
        if (btnPrintMain != null) {
            btnPrintMain.setEnabled(!printing);
            btnPrintMain.setAlpha(printing ? 0.55f : 1f);
            if (!printing) btnPrintMain.setText("Imprimir sticker");
        }
        if (btnFeedMain != null) {
            btnFeedMain.setEnabled(!printing);
            btnFeedMain.setAlpha(printing ? 0.55f : 1f);
        }
    }

    @Override
    public void onConnectionChanged(boolean connected, String message, boolean isError) {
        statusPill.setText(message);
        if (connected) {
            statusPill.setBackground(roundRect(Color.parseColor("#E8F8EE"), 10, 0, 0));
            statusPill.setTextColor(Color.parseColor("#166534"));
        } else if (isError) {
            statusPill.setBackground(roundRect(Color.parseColor("#FEECEB"), 10, 0, 0));
            statusPill.setTextColor(Color.parseColor("#991B1B"));
        } else {
            statusPill.setBackground(roundRect(Color.parseColor("#F0F2F5"), 10, 0, 0));
            statusPill.setTextColor(Color.parseColor("#374151"));
        }
    }

    @Override
    public void onProgress(String status) {
        if (btnPrintMain != null) btnPrintMain.setText(status);
    }

    @Override
    public void onPrintFinished(boolean success, String message) {
        setPrintingState(false);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        if (printer.isConnected()) {
            statusPill.setText(success ? "¡Listo para cortar!" : message);
            statusPill.setBackground(roundRect(Color.parseColor(success ? "#E8F8EE" : "#FEECEB"), 10, 0, 0));
            statusPill.setTextColor(Color.parseColor(success ? "#166534" : "#991B1B"));
        }
    }

    // ==================== UTILIDADES DE UI ====================

    private interface IntConsumer { void accept(int val); }

    private SeekBar.OnSeekBarChangeListener simpleSeek(IntConsumer fn) {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { fn.accept(progress); }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        };
    }

    private Button addToolChip(LinearLayout row, String label, View.OnClickListener click) {
        Button b = buildStyledButton(label, "#F3F4F6", "#111827", 12, 36);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.rightMargin = dp(6);
        row.addView(b, lp);
        return b;
    }

    private Button addMiniAction(LinearLayout row, String label, View.OnClickListener click) {
        Button b = buildStyledButton(label, "#FFFFFF", "#1E3A8A", 12, 32);
        b.setBackground(roundRect(Color.WHITE, 8, dp(1), Color.parseColor("#BFDBFE")));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        lp.rightMargin = dp(5);
        row.addView(b, lp);
        return b;
    }

    private FrameLayout paddedWrap(View child) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(18), dp(8), dp(18), dp(4));
        wrap.addView(child, matchWrap());
        return wrap;
    }

    private Button buildStyledButton(String label, String bgHex, String fgHex, int sp, int heightDp) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor(fgHex));
        b.setBackground(roundRect(Color.parseColor(bgHex), 10, 0, 0));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(heightDp));
        b.setMinimumHeight(dp(heightDp));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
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
