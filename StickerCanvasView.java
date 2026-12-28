package com.amalia.stickers;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;

import com.caverock.androidsvg.PreserveAspectRatio;
import com.caverock.androidsvg.SVG;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Lienzo interactivo por capas para Stickers PD01:
 * - Capas SVG (varios stickers a la vez), Texto y Foto/Imagen
 * - Mover con 1 dedo, agrandar y girar con 2 dedos
 * - Pincel negro (fino/grueso) y goma blanca encima de las capas
 * - Marcos / líneas de corte nativas (sin gastar tokens de IA)
 * - Deshacer / Rehacer y guardado/restaurado en JSON
 */
public class StickerCanvasView extends View {

    public static final int MODE_SELECT = 0;
    public static final int MODE_BRUSH_THIN = 1;
    public static final int MODE_BRUSH_THICK = 2;
    public static final int MODE_ERASER = 3;

    public static final String FRAME_NONE         = "NONE";
    public static final String FRAME_ROUND_DASHED = "ROUND_DASHED";
    public static final String FRAME_CIRCLE_DASHED= "CIRCLE_DASHED";
    public static final String FRAME_CLOUD_DASHED = "CLOUD_DASHED";
    public static final String FRAME_STAR_DASHED  = "STAR_DASHED";
    public static final String FRAME_ROUND_SOLID  = "ROUND_SOLID";

    public static final int LAYER_SVG   = 0;
    public static final int LAYER_TEXT  = 1;
    public static final int LAYER_PHOTO = 2;

    public static final int TEXT_STYLE_NORMAL  = 0;
    public static final int TEXT_STYLE_OUTLINE = 1;
    public static final int TEXT_STYLE_PILL    = 2;

    public interface OnChangeListener {
        void onCanvasChanged();
        void onSelectionChanged(int layerType, String textValue);
    }

    public static class Layer {
        public final int type;
        public String svgCode;
        public transient SVG parsedSvg;
        public String text;
        public int textStyle; // 0 normal, 1 outline blanco, 2 pastilla negra
        public Bitmap photoBitmap;
        public float cx; // 0..1 del ancho
        public float cy; // 0..1 del alto
        public float scale; // proporción respecto al tamaño del lienzo
        public float rotation; // grados
        public boolean flipX;

        Layer(int type) {
            this.type = type;
            this.cx = 0.5f;
            this.cy = 0.5f;
            this.scale = 0.68f;
            this.rotation = 0f;
            this.flipX = false;
            this.textStyle = TEXT_STYLE_NORMAL;
        }
    }

    public static class Stroke {
        public final boolean eraser;
        public final float widthRatio;
        public final List<Float> pts; // pares x,y normalizados 0..1

        Stroke(boolean eraser, float widthRatio, List<Float> pts) {
            this.eraser = eraser;
            this.widthRatio = widthRatio;
            this.pts = pts;
        }
    }

    private final List<Layer> layers = new ArrayList<>();
    private final List<Stroke> strokes = new ArrayList<>();
    private final List<String> undoStack = new ArrayList<>();
    private final List<String> redoStack = new ArrayList<>();

    private String frameType = FRAME_NONE;
    private int selectedIndex = -1;
    private int toolMode = MODE_SELECT;
    private OnChangeListener listener;

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

    // Estado táctil
    private boolean dragging = false;
    private boolean pinchActive = false;
    private boolean pushedUndoForGesture = false;
    private float startX, startY, startCx, startCy;
    private float startDist, startAngle, startScale, startRot;
    private Stroke activeStroke = null;
    private String preGestureSnapshot = null;

    public StickerCanvasView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);

        outlinePaint.setTypeface(Typeface.DEFAULT_BOLD);
        outlinePaint.setTextAlign(Paint.Align.CENTER);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeJoin(Paint.Join.ROUND);

        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setColor(Color.BLACK);
        framePaint.setStrokeCap(Paint.Cap.ROUND);
        framePaint.setStrokeJoin(Paint.Join.ROUND);

        selectPaint.setStyle(Paint.Style.STROKE);
        selectPaint.setColor(Color.parseColor("#2563EB"));
        selectPaint.setStrokeWidth(4f);
        selectPaint.setPathEffect(new DashPathEffect(new float[]{12f, 8f}, 0f));

        hintPaint.setColor(Color.parseColor("#9CA3AF"));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    public void setOnChangeListener(OnChangeListener l) {
        this.listener = l;
    }

    public void setToolMode(int mode) {
        this.toolMode = mode;
        invalidate();
    }

    public int getToolMode() {
        return toolMode;
    }

    public String getFrameType() {
        return frameType;
    }

    public void setFrameType(String type) {
        String next = type == null ? FRAME_NONE : type;
        if (!next.equals(this.frameType)) {
            pushUndo();
            this.frameType = next;
            notifyChanged();
            invalidate();
        }
    }

    public boolean isEmpty() {
        return layers.isEmpty() && strokes.isEmpty() && FRAME_NONE.equals(frameType);
    }

    public boolean hasPhotoLayer() {
        for (Layer l : layers) {
            if (l.type == LAYER_PHOTO) return true;
        }
        return false;
    }

    public int getSelectedLayerType() {
        if (selectedIndex >= 0 && selectedIndex < layers.size()) {
            return layers.get(selectedIndex).type;
        }
        return -1;
    }

    public String getSelectedSvgCode() {
        if (selectedIndex >= 0 && selectedIndex < layers.size()) {
            Layer l = layers.get(selectedIndex);
            if (l.type == LAYER_SVG) return l.svgCode;
        }
        // Si no hay SVG seleccionado pero solo hay uno en el lienzo, devolver ese para facilitar edición con IA
        Layer found = null;
        int count = 0;
        for (Layer l : layers) {
            if (l.type == LAYER_SVG) {
                found = l;
                count++;
            }
        }
        return count == 1 && found != null ? found.svgCode : null;
    }

    public String getSelectedText() {
        if (selectedIndex >= 0 && selectedIndex < layers.size()) {
            Layer l = layers.get(selectedIndex);
            if (l.type == LAYER_TEXT) return l.text;
        }
        return null;
    }

    public int getSelectedTextStyle() {
        if (selectedIndex >= 0 && selectedIndex < layers.size()) {
            Layer l = layers.get(selectedIndex);
            if (l.type == LAYER_TEXT) return l.textStyle;
        }
        return TEXT_STYLE_NORMAL;
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    private void pushUndo() {
        String snap = toJson();
        if (undoStack.isEmpty() || !undoStack.get(undoStack.size() - 1).equals(snap)) {
            undoStack.add(snap);
            if (undoStack.size() > 25) {
                undoStack.remove(0);
            }
        }
        redoStack.clear();
    }

    public void undo() {
        if (undoStack.isEmpty()) return;
        redoStack.add(toJson());
        String prev = undoStack.remove(undoStack.size() - 1);
        loadFromJsonInternal(prev);
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void redo() {
        if (redoStack.isEmpty()) return;
        undoStack.add(toJson());
        String next = redoStack.remove(redoStack.size() - 1);
        loadFromJsonInternal(next);
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void clearAll() {
        if (isEmpty()) return;
        pushUndo();
        layers.clear();
        strokes.clear();
        frameType = FRAME_NONE;
        selectedIndex = -1;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void addSvgLayer(String svgCode, boolean replaceSelectedIfSvg) {
        if (svgCode == null || svgCode.trim().isEmpty()) return;
        SVG parsed = parseSvgSafe(svgCode);
        if (parsed == null) return;
        pushUndo();

        if (replaceSelectedIfSvg) {
            int targetIdx = -1;
            if (selectedIndex >= 0 && selectedIndex < layers.size()
                    && layers.get(selectedIndex).type == LAYER_SVG) {
                targetIdx = selectedIndex;
            } else {
                int svgCount = 0;
                int onlyIdx = -1;
                for (int i = 0; i < layers.size(); i++) {
                    if (layers.get(i).type == LAYER_SVG) {
                        svgCount++;
                        onlyIdx = i;
                    }
                }
                if (svgCount == 1) targetIdx = onlyIdx;
            }
            if (targetIdx >= 0) {
                Layer target = layers.get(targetIdx);
                target.svgCode = svgCode;
                target.parsedSvg = parsed;
                selectedIndex = targetIdx;
                toolMode = MODE_SELECT;
                notifyChanged();
                notifySelection();
                invalidate();
                return;
            }
        }

        Layer l = new Layer(LAYER_SVG);
        l.svgCode = svgCode;
        l.parsedSvg = parsed;
        l.scale = layers.isEmpty() ? 0.72f : 0.48f;
        l.cx = 0.5f;
        l.cy = layers.isEmpty() ? 0.48f : 0.50f;
        layers.add(l);
        selectedIndex = layers.size() - 1;
        toolMode = MODE_SELECT;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void addTextLayer(String text, int style) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return;
        pushUndo();

        Layer l = new Layer(LAYER_TEXT);
        l.text = clean;
        l.textStyle = style;
        l.scale = 0.115f;
        l.cx = 0.5f;
        // Colocar abajo si ya hay un dibujo centrado
        l.cy = layers.isEmpty() ? 0.50f : 0.80f;
        layers.add(l);
        selectedIndex = layers.size() - 1;
        toolMode = MODE_SELECT;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void updateSelectedText(String newText, int style) {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        Layer l = layers.get(selectedIndex);
        if (l.type != LAYER_TEXT) return;
        String clean = newText == null ? "" : newText.trim();
        if (clean.isEmpty()) return;
        pushUndo();
        l.text = clean;
        l.textStyle = style;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void addPhotoLayer(Bitmap bmp) {
        if (bmp == null) return;
        pushUndo();
        // Guardar copia ligera <= 600 px para mantener JSON ágil
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        float sc = Math.min(1f, 600f / Math.max(w, h));
        int nw = Math.max(1, Math.round(w * sc));
        int nh = Math.max(1, Math.round(h * sc));
        Bitmap copy = Bitmap.createScaledBitmap(bmp, nw, nh, true);
        if (copy == bmp) {
            copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        }
        Layer l = new Layer(LAYER_PHOTO);
        l.photoBitmap = copy;
        l.scale = 0.72f;
        l.cx = 0.5f;
        l.cy = 0.5f;
        layers.add(l);
        selectedIndex = layers.size() - 1;
        toolMode = MODE_SELECT;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    // Acciones rápidas para el objeto seleccionado (ideales para niños de 7 años)
    public void scaleSelected(float factor) {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        Layer l = layers.get(selectedIndex);
        float minS = l.type == LAYER_TEXT ? 0.05f : 0.16f;
        float maxS = l.type == LAYER_TEXT ? 0.28f : 1.45f;
        l.scale = Math.max(minS, Math.min(maxS, l.scale * factor));
        notifyChanged();
        invalidate();
    }

    public void rotateSelected(float deltaDeg) {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        Layer l = layers.get(selectedIndex);
        l.rotation = (l.rotation + deltaDeg) % 360f;
        notifyChanged();
        invalidate();
    }

    public void flipSelected() {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        Layer l = layers.get(selectedIndex);
        l.flipX = !l.flipX;
        notifyChanged();
        invalidate();
    }

    public void bringSelectedForward() {
        if (selectedIndex < 0 || selectedIndex >= layers.size() - 1) return;
        pushUndo();
        Layer l = layers.remove(selectedIndex);
        selectedIndex++;
        layers.add(selectedIndex, l);
        notifyChanged();
        invalidate();
    }

    public void sendSelectedBackward() {
        if (selectedIndex <= 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        Layer l = layers.remove(selectedIndex);
        selectedIndex--;
        layers.add(selectedIndex, l);
        notifyChanged();
        invalidate();
    }

    public void duplicateSelected() {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        Layer src = layers.get(selectedIndex);
        Layer dup = new Layer(src.type);
        dup.svgCode = src.svgCode;
        dup.parsedSvg = src.svgCode != null ? parseSvgSafe(src.svgCode) : null;
        dup.text = src.text;
        dup.textStyle = src.textStyle;
        dup.photoBitmap = src.photoBitmap;
        dup.cx = Math.min(0.88f, src.cx + 0.06f);
        dup.cy = Math.min(0.88f, src.cy + 0.06f);
        dup.scale = src.scale;
        dup.rotation = src.rotation;
        dup.flipX = src.flipX;
        layers.add(dup);
        selectedIndex = layers.size() - 1;
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void deleteSelected() {
        if (selectedIndex < 0 || selectedIndex >= layers.size()) return;
        pushUndo();
        layers.remove(selectedIndex);
        selectedIndex = layers.isEmpty() ? -1 : Math.min(selectedIndex, layers.size() - 1);
        notifyChanged();
        notifySelection();
        invalidate();
    }

    public void loadFromJson(String json, boolean clearUndo) {
        if (clearUndo) {
            undoStack.clear();
            redoStack.clear();
        } else {
            pushUndo();
        }
        loadFromJsonInternal(json);
        notifyChanged();
        notifySelection();
        invalidate();
    }

    private void loadFromJsonInternal(String json) {
        layers.clear();
        strokes.clear();
        frameType = FRAME_NONE;
        selectedIndex = -1;
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(json);
            frameType = root.optString("frame", FRAME_NONE);
            JSONArray lArr = root.optJSONArray("layers");
            if (lArr != null) {
                for (int i = 0; i < lArr.length(); i++) {
                    JSONObject o = lArr.optJSONObject(i);
                    if (o == null) continue;
                    String typeStr = o.optString("type", "SVG");
                    Layer l;
                    if ("TEXT".equals(typeStr)) {
                        l = new Layer(LAYER_TEXT);
                        l.text = o.optString("text", "");
                        l.textStyle = o.optInt("textStyle", TEXT_STYLE_NORMAL);
                    } else if ("PHOTO".equals(typeStr)) {
                        l = new Layer(LAYER_PHOTO);
                        String b64 = o.optString("photoB64", "");
                        if (!b64.isEmpty()) {
                            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                            l.photoBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        }
                        if (l.photoBitmap == null) continue;
                    } else {
                        l = new Layer(LAYER_SVG);
                        l.svgCode = o.optString("svg", "");
                        l.parsedSvg = parseSvgSafe(l.svgCode);
                        if (l.parsedSvg == null) continue;
                    }
                    l.cx = (float) o.optDouble("cx", 0.5);
                    l.cy = (float) o.optDouble("cy", 0.5);
                    l.scale = (float) o.optDouble("scale", 0.65);
                    l.rotation = (float) o.optDouble("rotation", 0.0);
                    l.flipX = o.optBoolean("flipX", false);
                    layers.add(l);
                }
            }
            JSONArray sArr = root.optJSONArray("strokes");
            if (sArr != null) {
                for (int i = 0; i < sArr.length(); i++) {
                    JSONObject so = sArr.optJSONObject(i);
                    if (so == null) continue;
                    boolean er = so.optBoolean("eraser", false);
                    float wr = (float) so.optDouble("w", 0.015);
                    JSONArray pArr = so.optJSONArray("pts");
                    if (pArr == null || pArr.length() < 2) continue;
                    List<Float> pts = new ArrayList<>(pArr.length());
                    for (int j = 0; j < pArr.length(); j++) {
                        pts.add((float) pArr.optDouble(j, 0.0));
                    }
                    strokes.add(new Stroke(er, wr, pts));
                }
            }
            if (!layers.isEmpty()) {
                selectedIndex = layers.size() - 1;
            }
        } catch (Exception ignored) {}
    }

    public String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("frame", frameType);

            JSONArray lArr = new JSONArray();
            for (Layer l : layers) {
                JSONObject o = new JSONObject();
                if (l.type == LAYER_SVG) {
                    o.put("type", "SVG");
                    o.put("svg", l.svgCode == null ? "" : l.svgCode);
                } else if (l.type == LAYER_TEXT) {
                    o.put("type", "TEXT");
                    o.put("text", l.text == null ? "" : l.text);
                    o.put("textStyle", l.textStyle);
                } else if (l.type == LAYER_PHOTO && l.photoBitmap != null) {
                    o.put("type", "PHOTO");
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    l.photoBitmap.compress(Bitmap.CompressFormat.PNG, 90, baos);
                    o.put("photoB64", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP));
                } else {
                    continue;
                }
                o.put("cx", l.cx);
                o.put("cy", l.cy);
                o.put("scale", l.scale);
                o.put("rotation", l.rotation);
                o.put("flipX", l.flipX);
                lArr.put(o);
            }
            root.put("layers", lArr);

            JSONArray sArr = new JSONArray();
            for (Stroke s : strokes) {
                JSONObject so = new JSONObject();
                so.put("eraser", s.eraser);
                so.put("w", s.widthRatio);
                JSONArray pArr = new JSONArray();
                for (Float v : s.pts) {
                    pArr.put(Math.round(v * 10000f) / 10000.0);
                }
                so.put("pts", pArr);
                sArr.put(so);
            }
            root.put("strokes", sArr);
            return root.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int maxH = Math.round(350f * getResources().getDisplayMetrics().density);
        int h = Math.min(w, maxH);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        renderAll(canvas, w, h, true);
    }

    public Bitmap exportBitmap(int sizePx) {
        int sz = Math.max(128, sizePx);
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        renderAll(c, sz, sz, false);
        return bmp;
    }

    private void renderAll(Canvas canvas, int w, int h, boolean showUiHints) {
        canvas.drawColor(Color.WHITE);
        float dim = Math.min(w, h);

        if (showUiHints && isEmpty()) {
            hintPaint.setTextSize(dim * 0.052f);
            canvas.drawText("Elige un dibujo, agrega texto", w / 2f, h / 2f - dim * 0.03f, hintPaint);
            canvas.drawText("o usa la varita de IA abajo", w / 2f, h / 2f + dim * 0.045f, hintPaint);
            return;
        }

        // 1. Capas
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            float x = l.cx * w;
            float y = l.cy * h;
            RectF box = measureLayerLocalBox(l, dim);

            canvas.save();
            canvas.translate(x, y);
            canvas.rotate(l.rotation);
            if (l.flipX) canvas.scale(-1f, 1f);

            if (l.type == LAYER_SVG && l.parsedSvg != null) {
                try {
                    l.parsedSvg.setDocumentWidth("100%");
                    l.parsedSvg.setDocumentHeight("100%");
                    l.parsedSvg.setDocumentPreserveAspectRatio(PreserveAspectRatio.LETTERBOX);
                    l.parsedSvg.renderToCanvas(canvas, box);
                } catch (Exception ignored) {}
            } else if (l.type == LAYER_PHOTO && l.photoBitmap != null && !l.photoBitmap.isRecycled()) {
                canvas.drawBitmap(l.photoBitmap, null, box, bitmapPaint);
            } else if (l.type == LAYER_TEXT && l.text != null) {
                drawTextContent(canvas, l, dim);
            }
            canvas.restore();

            if (showUiHints && toolMode == MODE_SELECT && i == selectedIndex) {
                canvas.save();
                canvas.translate(x, y);
                canvas.rotate(l.rotation);
                RectF sel = new RectF(box.left - 8, box.top - 8, box.right + 8, box.bottom + 8);
                canvas.drawRect(sel, selectPaint);
                canvas.restore();
            }
        }

        // 2. Trazos de pincel / borrador blanco
        for (Stroke s : strokes) {
            if (s.pts.size() < 2) continue;
            strokePaint.setColor(s.eraser ? Color.WHITE : Color.BLACK);
            strokePaint.setStrokeWidth(Math.max(2f, dim * s.widthRatio));
            Path p = new Path();
            p.moveTo(s.pts.get(0) * w, s.pts.get(1) * h);
            if (s.pts.size() == 2) {
                p.lineTo(s.pts.get(0) * w + 0.5f, s.pts.get(1) * h + 0.5f);
            } else {
                for (int i = 2; i < s.pts.size(); i += 2) {
                    p.lineTo(s.pts.get(i) * w, s.pts.get(i + 1) * h);
                }
            }
            canvas.drawPath(p, strokePaint);
        }

        // 3. Marco / línea de corte nativa (encima, sin gastar IA)
        if (!FRAME_NONE.equals(frameType)) {
            drawFrame(canvas, w, h, frameType);
        }
    }

    private void drawTextContent(Canvas canvas, Layer l, float dim) {
        float textSize = Math.max(12f, dim * l.scale);
        textPaint.setTextSize(textSize);
        float maxW = dim * 0.88f;
        float tw = textPaint.measureText(l.text);
        if (tw > maxW && tw > 0f) {
            textSize = Math.max(10f, textSize * (maxW / tw));
            textPaint.setTextSize(textSize);
        }
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = -(fm.ascent + fm.descent) / 2f;

        if (l.textStyle == TEXT_STYLE_PILL) {
            float halfW = textPaint.measureText(l.text) / 2f + textSize * 0.42f;
            float halfH = (fm.descent - fm.ascent) / 2f + textSize * 0.22f;
            Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
            pill.setColor(Color.BLACK);
            canvas.drawRoundRect(new RectF(-halfW, -halfH, halfW, halfH), halfH, halfH, pill);
            textPaint.setColor(Color.WHITE);
            canvas.drawText(l.text, 0f, baseline, textPaint);
        } else if (l.textStyle == TEXT_STYLE_OUTLINE) {
            outlinePaint.setTextSize(textSize);
            outlinePaint.setColor(Color.WHITE);
            outlinePaint.setStrokeWidth(Math.max(4f, textSize * 0.24f));
            canvas.drawText(l.text, 0f, baseline, outlinePaint);
            textPaint.setColor(Color.BLACK);
            canvas.drawText(l.text, 0f, baseline, textPaint);
        } else {
            textPaint.setColor(Color.BLACK);
            canvas.drawText(l.text, 0f, baseline, textPaint);
        }
    }

    private RectF measureLayerLocalBox(Layer l, float dim) {
        if (l.type == LAYER_TEXT && l.text != null) {
            float textSize = Math.max(12f, dim * l.scale);
            textPaint.setTextSize(textSize);
            float maxW = dim * 0.88f;
            float tw = textPaint.measureText(l.text);
            if (tw > maxW && tw > 0f) {
                textSize = Math.max(10f, textSize * (maxW / tw));
                textPaint.setTextSize(textSize);
                tw = textPaint.measureText(l.text);
            }
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float th = fm.descent - fm.ascent;
            float padX = l.textStyle == TEXT_STYLE_PILL ? textSize * 0.42f : textSize * 0.16f;
            float padY = l.textStyle == TEXT_STYLE_PILL ? textSize * 0.22f : textSize * 0.08f;
            return new RectF(-tw / 2f - padX, -th / 2f - padY, tw / 2f + padX, th / 2f + padY);
        } else if (l.type == LAYER_PHOTO && l.photoBitmap != null) {
            float bw = l.photoBitmap.getWidth();
            float bh = l.photoBitmap.getHeight();
            float side = dim * l.scale;
            float aspect = bh > 0 ? bw / bh : 1f;
            float rw = aspect >= 1f ? side : side * aspect;
            float rh = aspect >= 1f ? side / aspect : side;
            return new RectF(-rw / 2f, -rh / 2f, rw / 2f, rh / 2f);
        } else {
            float half = (dim * l.scale) / 2f;
            return new RectF(-half, -half, half, half);
        }
    }

    private void drawFrame(Canvas canvas, int w, int h, String type) {
        drawFrameWithPaint(canvas, w, h, type, framePaint);
    }

    private static void drawFrameWithPaint(Canvas canvas, int w, int h, String type, Paint framePaint) {
        float dim = Math.min(w, h);
        float margin = dim * 0.045f;
        float sw = Math.max(4f, dim * 0.015f);
        framePaint.setStrokeWidth(sw);

        if (FRAME_ROUND_SOLID.equals(type)) {
            framePaint.setPathEffect(null);
            float rad = dim * 0.09f;
            canvas.drawRoundRect(new RectF(margin, margin, w - margin, h - margin), rad, rad, framePaint);
        } else if (FRAME_ROUND_DASHED.equals(type)) {
            framePaint.setPathEffect(new DashPathEffect(new float[]{dim * 0.04f, dim * 0.025f}, 0f));
            float rad = dim * 0.11f;
            canvas.drawRoundRect(new RectF(margin, margin, w - margin, h - margin), rad, rad, framePaint);
        } else if (FRAME_CIRCLE_DASHED.equals(type)) {
            framePaint.setPathEffect(new DashPathEffect(new float[]{dim * 0.04f, dim * 0.025f}, 0f));
            float rad = (dim / 2f) - margin;
            canvas.drawCircle(w / 2f, h / 2f, rad, framePaint);
        } else if (FRAME_CLOUD_DASHED.equals(type)) {
            framePaint.setPathEffect(new DashPathEffect(new float[]{dim * 0.032f, dim * 0.022f}, 0f));
            Path cloud = new Path();
            float cx = w / 2f;
            float cy = h / 2f;
            int lobes = 12;
            float rOuter = dim * 0.455f;
            float rInner = dim * 0.39f;
            for (int i = 0; i < lobes; i++) {
                double a1 = Math.toRadians(i * (360.0 / lobes));
                double am = Math.toRadians((i + 0.5) * (360.0 / lobes));
                double a2 = Math.toRadians((i + 1) * (360.0 / lobes));
                float x1 = (float) (cx + rInner * Math.cos(a1));
                float y1 = (float) (cy + rInner * Math.sin(a1));
                float xm = (float) (cx + (rOuter + dim * 0.025f) * Math.cos(am));
                float ym = (float) (cy + (rOuter + dim * 0.025f) * Math.sin(am));
                float x2 = (float) (cx + rInner * Math.cos(a2));
                float y2 = (float) (cy + rInner * Math.sin(a2));
                if (i == 0) cloud.moveTo(x1, y1);
                cloud.quadTo(xm, ym, x2, y2);
            }
            cloud.close();
            canvas.drawPath(cloud, framePaint);
        } else if (FRAME_STAR_DASHED.equals(type)) {
            framePaint.setPathEffect(new DashPathEffect(new float[]{dim * 0.03f, dim * 0.022f}, 0f));
            Path star = new Path();
            float cx = w / 2f;
            float cy = h / 2f;
            float rOuter = dim * 0.46f;
            float rInner = dim * 0.33f;
            int pts = 16;
            for (int i = 0; i < pts; i++) {
                double a = Math.toRadians(i * (360.0 / pts) - 90.0);
                float r = (i % 2 == 0) ? rOuter : rInner;
                float px = (float) (cx + r * Math.cos(a));
                float py = (float) (cy + r * Math.sin(a));
                if (i == 0) star.moveTo(px, py);
                else star.lineTo(px, py);
            }
            star.close();
            canvas.drawPath(star, framePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return false;

        if (toolMode != MODE_SELECT) {
            return handleBrushTouch(event, w, h);
        }
        return handleSelectTouch(event, w, h);
    }

    private boolean handleBrushTouch(MotionEvent event, int w, int h) {
        float nx = Math.max(0f, Math.min(1f, event.getX() / (float) w));
        float ny = Math.max(0f, Math.min(1f, event.getY() / (float) h));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                pushUndo();
                boolean eraser = (toolMode == MODE_ERASER);
                float wr = toolMode == MODE_BRUSH_THIN ? 0.012f : (eraser ? 0.065f : 0.026f);
                List<Float> pts = new ArrayList<>();
                pts.add(nx);
                pts.add(ny);
                activeStroke = new Stroke(eraser, wr, pts);
                strokes.add(activeStroke);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (activeStroke != null) {
                    activeStroke.pts.add(nx);
                    activeStroke.pts.add(ny);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                activeStroke = null;
                notifyChanged();
                performClick();
                invalidate();
                return true;
        }
        return false;
    }

    private boolean handleSelectTouch(MotionEvent event, int w, int h) {
        float dim = Math.min(w, h);
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                float x = event.getX();
                float y = event.getY();
                int hit = hitTestLayer(x, y, w, h, dim);
                if (hit >= 0) {
                    selectedIndex = hit;
                    Layer sel = layers.get(selectedIndex);
                    preGestureSnapshot = toJson();
                    pushedUndoForGesture = false;
                    dragging = true;
                    pinchActive = false;
                    startX = x;
                    startY = y;
                    startCx = sel.cx;
                    startCy = sel.cy;
                    notifySelection();
                } else {
                    selectedIndex = -1;
                    dragging = false;
                    notifySelection();
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() >= 2 && selectedIndex >= 0 && selectedIndex < layers.size()) {
                    Layer sel = layers.get(selectedIndex);
                    pinchActive = true;
                    dragging = false;
                    startDist = pointerDistance(event);
                    startAngle = pointerAngle(event);
                    startScale = sel.scale;
                    startRot = sel.rotation;
                    if (preGestureSnapshot == null) preGestureSnapshot = toJson();
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (selectedIndex < 0 || selectedIndex >= layers.size()) return true;
                Layer sel = layers.get(selectedIndex);
                if (pinchActive && event.getPointerCount() >= 2) {
                    if (!pushedUndoForGesture && preGestureSnapshot != null) {
                        undoStack.add(preGestureSnapshot);
                        redoStack.clear();
                        pushedUndoForGesture = true;
                    }
                    float dist = pointerDistance(event);
                    if (startDist > 12f) {
                        float ratio = dist / startDist;
                        float minS = sel.type == LAYER_TEXT ? 0.05f : 0.16f;
                        float maxS = sel.type == LAYER_TEXT ? 0.28f : 1.45f;
                        sel.scale = Math.max(minS, Math.min(maxS, startScale * ratio));
                    }
                    float angle = pointerAngle(event);
                    sel.rotation = startRot + (angle - startAngle);
                    invalidate();
                } else if (dragging) {
                    float dx = event.getX() - startX;
                    float dy = event.getY() - startY;
                    if (Math.hypot(dx, dy) > 4f && !pushedUndoForGesture && preGestureSnapshot != null) {
                        undoStack.add(preGestureSnapshot);
                        redoStack.clear();
                        pushedUndoForGesture = true;
                    }
                    sel.cx = Math.max(0.05f, Math.min(0.95f, startCx + dx / (float) w));
                    sel.cy = Math.max(0.05f, Math.min(0.95f, startCy + dy / (float) h));
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                pinchActive = false;
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (pushedUndoForGesture) {
                    notifyChanged();
                }
                dragging = false;
                pinchActive = false;
                pushedUndoForGesture = false;
                preGestureSnapshot = null;
                performClick();
                return true;
        }
        return super.onTouchEvent(event);
    }

    private int hitTestLayer(float x, float y, int w, int h, float dim) {
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer l = layers.get(i);
            float dx = x - l.cx * w;
            float dy = y - l.cy * h;
            double rad = Math.toRadians(-l.rotation);
            float lx = (float) (dx * Math.cos(rad) - dy * Math.sin(rad));
            float ly = (float) (dx * Math.sin(rad) + dy * Math.cos(rad));
            RectF box = measureLayerLocalBox(l, dim);
            float pad = 22f;
            if (lx >= box.left - pad && lx <= box.right + pad
                    && ly >= box.top - pad && ly <= box.bottom + pad) {
                return i;
            }
        }
        return -1;
    }

    private float pointerDistance(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    private float pointerAngle(MotionEvent e) {
        float dx = e.getX(1) - e.getX(0);
        float dy = e.getY(1) - e.getY(0);
        return (float) Math.toDegrees(Math.atan2(dy, dx));
    }

    private void notifyChanged() {
        if (listener != null) listener.onCanvasChanged();
    }

    private void notifySelection() {
        if (listener == null) return;
        int t = getSelectedLayerType();
        String txt = (t == LAYER_TEXT) ? getSelectedText() : null;
        listener.onSelectionChanged(t, txt);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    public static SVG parseSvgSafe(String svgCode) {
        if (svgCode == null || svgCode.trim().isEmpty()) return null;
        try {
            SVG svg = SVG.getFromString(svgCode);
            if (svg.getDocumentViewBox() == null) {
                float dw = svg.getDocumentWidth();
                float dh = svg.getDocumentHeight();
                if (dw > 0 && dh > 0) {
                    svg.setDocumentViewBox(0f, 0f, dw, dh);
                } else {
                    svg.setDocumentViewBox(0f, 0f, 400f, 400f);
                }
            }
            return svg;
        } catch (Exception e) {
            return null;
        }
    }

    public static Bitmap renderSvgToBitmap(String svgCode, int sizePx) {
        SVG svg = parseSvgSafe(svgCode);
        if (svg == null) return null;
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        try {
            float pad = sizePx * 0.08f;
            svg.setDocumentWidth("100%");
            svg.setDocumentHeight("100%");
            svg.setDocumentPreserveAspectRatio(PreserveAspectRatio.LETTERBOX);
            svg.renderToCanvas(c, new RectF(pad, pad, sizePx - pad, sizePx - pad));
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Renderiza una miniatura desde JSON sin instanciar un View (seguro en hilos secundarios).
     */
    public static Bitmap renderJsonThumbnail(String json, int sizePx) {
        if (json == null || json.trim().isEmpty()) return null;
        int sz = Math.max(96, sizePx);
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);
        float dim = sz;

        Paint tPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tPaint.setTypeface(Typeface.DEFAULT_BOLD);
        tPaint.setTextAlign(Paint.Align.CENTER);

        Paint oPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        oPaint.setTypeface(Typeface.DEFAULT_BOLD);
        oPaint.setTextAlign(Paint.Align.CENTER);
        oPaint.setStyle(Paint.Style.STROKE);
        oPaint.setStrokeJoin(Paint.Join.ROUND);

        Paint bPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

        try {
            JSONObject root = new JSONObject(json);
            String frame = root.optString("frame", FRAME_NONE);
            JSONArray lArr = root.optJSONArray("layers");
            if (lArr != null) {
                for (int i = 0; i < lArr.length(); i++) {
                    JSONObject o = lArr.optJSONObject(i);
                    if (o == null) continue;
                    String typeStr = o.optString("type", "SVG");
                    float cx = (float) o.optDouble("cx", 0.5) * sz;
                    float cy = (float) o.optDouble("cy", 0.5) * sz;
                    float sc = (float) o.optDouble("scale", 0.65);
                    float rot = (float) o.optDouble("rotation", 0.0);
                    boolean flipX = o.optBoolean("flipX", false);

                    canvas.save();
                    canvas.translate(cx, cy);
                    canvas.rotate(rot);
                    if (flipX) canvas.scale(-1f, 1f);

                    if ("TEXT".equals(typeStr)) {
                        String text = o.optString("text", "");
                        int style = o.optInt("textStyle", TEXT_STYLE_NORMAL);
                        float textSize = Math.max(8f, dim * sc);
                        tPaint.setTextSize(textSize);
                        float maxW = dim * 0.88f;
                        float tw = tPaint.measureText(text);
                        if (tw > maxW && tw > 0f) {
                            textSize = Math.max(6f, textSize * (maxW / tw));
                            tPaint.setTextSize(textSize);
                        }
                        Paint.FontMetrics fm = tPaint.getFontMetrics();
                        float base = -(fm.ascent + fm.descent) / 2f;
                        if (style == TEXT_STYLE_PILL) {
                            float hw = tPaint.measureText(text) / 2f + textSize * 0.42f;
                            float hh = (fm.descent - fm.ascent) / 2f + textSize * 0.22f;
                            Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
                            pill.setColor(Color.BLACK);
                            canvas.drawRoundRect(new RectF(-hw, -hh, hw, hh), hh, hh, pill);
                            tPaint.setColor(Color.WHITE);
                            canvas.drawText(text, 0f, base, tPaint);
                        } else if (style == TEXT_STYLE_OUTLINE) {
                            oPaint.setTextSize(textSize);
                            oPaint.setColor(Color.WHITE);
                            oPaint.setStrokeWidth(Math.max(2f, textSize * 0.24f));
                            canvas.drawText(text, 0f, base, oPaint);
                            tPaint.setColor(Color.BLACK);
                            canvas.drawText(text, 0f, base, tPaint);
                        } else {
                            tPaint.setColor(Color.BLACK);
                            canvas.drawText(text, 0f, base, tPaint);
                        }
                    } else if ("PHOTO".equals(typeStr)) {
                        String b64 = o.optString("photoB64", "");
                        if (!b64.isEmpty()) {
                            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                            Bitmap pb = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                            if (pb != null) {
                                float side = dim * sc;
                                float aspect = pb.getHeight() > 0 ? pb.getWidth() / (float) pb.getHeight() : 1f;
                                float rw = aspect >= 1f ? side : side * aspect;
                                float rh = aspect >= 1f ? side / aspect : side;
                                canvas.drawBitmap(pb, null, new RectF(-rw / 2f, -rh / 2f, rw / 2f, rh / 2f), bPaint);
                                pb.recycle();
                            }
                        }
                    } else {
                        SVG svg = parseSvgSafe(o.optString("svg", ""));
                        if (svg != null) {
                            float half = (dim * sc) / 2f;
                            svg.setDocumentWidth("100%");
                            svg.setDocumentHeight("100%");
                            svg.setDocumentPreserveAspectRatio(PreserveAspectRatio.LETTERBOX);
                            svg.renderToCanvas(canvas, new RectF(-half, -half, half, half));
                        }
                    }
                    canvas.restore();
                }
            }
            if (!FRAME_NONE.equals(frame)) {
                Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
                fp.setStyle(Paint.Style.STROKE);
                fp.setColor(Color.BLACK);
                fp.setStrokeCap(Paint.Cap.ROUND);
                fp.setStrokeJoin(Paint.Join.ROUND);
                drawFrameWithPaint(canvas, sz, sz, frame, fp);
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }
}
