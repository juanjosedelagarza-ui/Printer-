package com.amalia.stickers;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Administra las carpetas del catálogo (starter + OpenMoji),
 * Mis creaciones, Favoritos, Etiquetas y el borrador automático.
 */
public class CatalogRepository {

    public static final String FOLDER_CREATIONS = "mis-creaciones";
    public static final String FOLDER_FAVORITES = "favoritos";
    public static final String FOLDER_LABELS    = "etiquetas";

    public static final String GROUP_SMILEYS    = "smileys-emotion";
    public static final String GROUP_PEOPLE     = "people-body";
    public static final String GROUP_ANIMALS    = "animals-nature";
    public static final String GROUP_FOOD       = "food-drink";
    public static final String GROUP_TRAVEL     = "travel-places";
    public static final String GROUP_ACTIVITIES = "activities";
    public static final String GROUP_OBJECTS    = "objects";
    public static final String GROUP_SYMBOLS    = "symbols";

    private static final String PREF_FAVORITES = "favorites_ids";

    public static class FolderDef {
        public final String id;
        public final String title;
        public final String badge;
        public final boolean special;

        FolderDef(String id, String title, String badge, boolean special) {
            this.id = id;
            this.title = title;
            this.badge = badge;
            this.special = special;
        }
    }

    public static class Item {
        public final String id;
        public final String group;
        public final String title;
        public final String assetPath; // null si es creación/etiqueta
        public final String tags;
        public final boolean isStarter;
        public final boolean isCreation;
        public final boolean isLabelTemplate;
        public final String templateKey;
        public final long updatedAt;

        public Item(String id, String group, String title, String assetPath, String tags,
                    boolean isStarter, boolean isCreation, boolean isLabelTemplate,
                    String templateKey, long updatedAt) {
            this.id = id;
            this.group = group;
            this.title = title;
            this.assetPath = assetPath;
            this.tags = tags == null ? "" : tags;
            this.isStarter = isStarter;
            this.isCreation = isCreation;
            this.isLabelTemplate = isLabelTemplate;
            this.templateKey = templateKey;
            this.updatedAt = updatedAt;
        }
    }

    public static final List<FolderDef> ALL_FOLDERS = Collections.unmodifiableList(Arrays.asList(
            new FolderDef(FOLDER_CREATIONS, "Mis creaciones", "★", true),
            new FolderDef(FOLDER_FAVORITES, "Favoritos", "♥", true),
            new FolderDef(FOLDER_LABELS, "Etiquetas", "ABC", true),
            new FolderDef(GROUP_ANIMALS, "Animales y naturaleza", "🐾", false),
            new FolderDef(GROUP_SMILEYS, "Caritas y emociones", "☺", false),
            new FolderDef(GROUP_FOOD, "Comida y postres", "✿", false),
            new FolderDef(GROUP_ACTIVITIES, "Deportes y actividades", "⚽", false),
            new FolderDef(GROUP_PEOPLE, "Personas y gestos", "✋", false),
            new FolderDef(GROUP_TRAVEL, "Viajes y lugares", "✈", false),
            new FolderDef(GROUP_OBJECTS, "Objetos", "✎", false),
            new FolderDef(GROUP_SYMBOLS, "Símbolos y formas", "★", false)
    ));

    private final Context context;
    private final SharedPreferences prefs;
    private final File creationsDir;
    private final File draftFile;

    private final List<Item> catalogItems = new ArrayList<>();
    private final Map<String, Item> catalogMap = new HashMap<>();
    private final Map<String, String> svgCache = new HashMap<>();
    private final List<Item> labelTemplates = new ArrayList<>();
    private boolean catalogLoaded = false;

    public CatalogRepository(Context context, SharedPreferences prefs) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
        this.creationsDir = new File(this.context.getFilesDir(), "creations");
        if (!this.creationsDir.exists()) {
            this.creationsDir.mkdirs();
        }
        this.draftFile = new File(this.context.getFilesDir(), "draft.json");
        initLabelTemplates();
    }

    private void initLabelTemplates() {
        labelTemplates.clear();
        labelTemplates.add(new Item("tpl:cuaderno", FOLDER_LABELS, "Cuaderno escolar", null,
                "cuaderno escuela nombre libreta", false, false, true, "cuaderno", 0));
        labelTemplates.add(new Item("tpl:hecho_por", FOLDER_LABELS, "Hecho por Amalia", null,
                "hecho por amalia firma regalo", false, false, true, "hecho_por", 0));
        labelTemplates.add(new Item("tpl:mi_lista", FOLDER_LABELS, "Mi lista", null,
                "lista pendientes tarea notas", false, false, true, "mi_lista", 0));
        labelTemplates.add(new Item("tpl:propiedad", FOLDER_LABELS, "Para frascos / juegos", null,
                "frasco juego caja propiedad nombre", false, false, true, "propiedad", 0));
        labelTemplates.add(new Item("tpl:feliz_dia", FOLDER_LABELS, "¡Feliz día!", null,
                "feliz cumple fiesta tarjeta regalo", false, false, true, "feliz_dia", 0));
        labelTemplates.add(new Item("tpl:recado", FOLDER_LABELS, "Recado rápido", null,
                "nota recado mensaje marco", false, false, true, "recado", 0));
    }

    public synchronized void ensureCatalogLoaded() {
        if (catalogLoaded) return;
        catalogLoaded = true;
        catalogItems.clear();
        catalogMap.clear();
        loadIndex("starter", "starter/index.json", true);
        loadIndex("openmoji", "openmoji/index.json", false);
    }

    private void loadIndex(String folder, String indexAsset, boolean isStarter) {
        AssetManager am = context.getAssets();
        try (InputStream is = am.open(indexAsset)) {
            String raw = readStreamToString(is);
            JSONObject obj = new JSONObject(raw);
            JSONArray arr = obj.optJSONArray("items");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String id = it.optString("id", "");
                String group = it.optString("group", GROUP_SYMBOLS);
                String title = it.optString("title", id);
                String file = it.optString("file", "");
                String tags = it.optString("tags", "");
                if (id.isEmpty() || file.isEmpty()) continue;
                String fullPath = folder + "/" + file;
                Item item = new Item(id, group, title, fullPath, tags, isStarter, false, false, null, 0);
                catalogItems.add(item);
                catalogMap.put(id, item);
            }
        } catch (Exception ignored) {
            // Si openmoji/index.json no está aún presente, la app sigue funcionando con starter/
        }
    }

    public List<Item> getItemsForFolder(String folderId) {
        ensureCatalogLoaded();
        if (FOLDER_CREATIONS.equals(folderId)) {
            return listCreations();
        }
        if (FOLDER_FAVORITES.equals(folderId)) {
            return listFavorites();
        }
        if (FOLDER_LABELS.equals(folderId)) {
            return new ArrayList<>(labelTemplates);
        }
        List<Item> out = new ArrayList<>();
        for (Item it : catalogItems) {
            if (folderId.equals(it.group)) {
                out.add(it);
            }
        }
        return out;
    }

    public int getFolderCount(String folderId) {
        ensureCatalogLoaded();
        if (FOLDER_CREATIONS.equals(folderId)) return listCreations().size();
        if (FOLDER_FAVORITES.equals(folderId)) return listFavorites().size();
        if (FOLDER_LABELS.equals(folderId)) return labelTemplates.size();
        int count = 0;
        for (Item it : catalogItems) {
            if (folderId.equals(it.group)) count++;
        }
        return count;
    }

    public List<Item> search(String query) {
        ensureCatalogLoaded();
        String norm = SafetyFilter.normalize(query);
        if (norm.isEmpty()) return new ArrayList<>();
        String[] terms = norm.split(" ");
        List<Item> out = new ArrayList<>();
        for (Item c : listCreations()) {
            if (matchesTerms(c, terms)) out.add(c);
        }
        for (Item t : labelTemplates) {
            if (matchesTerms(t, terms)) out.add(t);
        }
        for (Item it : catalogItems) {
            if (matchesTerms(it, terms)) out.add(it);
        }
        return out;
    }

    private boolean matchesTerms(Item it, String[] terms) {
        String hay = SafetyFilter.normalize(it.title + " " + it.tags + " " + it.group);
        for (String term : terms) {
            if (!term.isEmpty() && !hay.contains(term)) {
                return false;
            }
        }
        return true;
    }

    public String readAssetSvg(Item item) {
        if (item == null || item.assetPath == null) return null;
        synchronized (svgCache) {
            String cached = svgCache.get(item.assetPath);
            if (cached != null) return cached;
        }
        try (InputStream is = context.getAssets().open(item.assetPath)) {
            String svg = readStreamToString(is);
            synchronized (svgCache) {
                if (svgCache.size() > 160) {
                    svgCache.clear();
                }
                svgCache.put(item.assetPath, svg);
            }
            return svg;
        } catch (Exception e) {
            return null;
        }
    }

    public String readStarterSvg(String name) {
        try (InputStream is = context.getAssets().open("starter/" + name + ".svg")) {
            return readStreamToString(is);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- Favoritos ----------
    public Set<String> getFavoriteIds() {
        Set<String> raw = prefs.getStringSet(PREF_FAVORITES, null);
        return raw == null ? new HashSet<String>() : new HashSet<>(raw);
    }

    public boolean isFavorite(String id) {
        return id != null && getFavoriteIds().contains(id);
    }

    public boolean toggleFavorite(String id) {
        if (id == null || id.isEmpty()) return false;
        Set<String> set = getFavoriteIds();
        boolean nowFav;
        if (set.contains(id)) {
            set.remove(id);
            nowFav = false;
        } else {
            set.add(id);
            nowFav = true;
        }
        prefs.edit().putStringSet(PREF_FAVORITES, set).apply();
        return nowFav;
    }

    private List<Item> listFavorites() {
        Set<String> favs = getFavoriteIds();
        List<Item> out = new ArrayList<>();
        for (Item c : listCreations()) {
            if (favs.contains(c.id)) out.add(c);
        }
        for (Item t : labelTemplates) {
            if (favs.contains(t.id)) out.add(t);
        }
        for (Item it : catalogItems) {
            if (favs.contains(it.id)) out.add(it);
        }
        return out;
    }

    // ---------- Mis creaciones ----------
    public List<Item> listCreations() {
        List<Item> out = new ArrayList<>();
        File[] files = creationsDir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            String n = f.getName();
            if (!n.endsWith(".json")) continue;
            try {
                String raw = readFileToString(f);
                JSONObject o = new JSONObject(raw);
                String id = o.optString("id", n.substring(0, n.length() - 5));
                String title = o.optString("title", "Mi sticker");
                long updated = o.optLong("updatedAt", f.lastModified());
                out.add(new Item(id, FOLDER_CREATIONS, title, null, "mi creacion guardado",
                        false, true, false, null, updated));
            } catch (Exception ignored) {}
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
        return out;
    }

    public String saveCreation(String existingId, String title, String canvasJson, Bitmap thumbnail) {
        String id = (existingId != null && existingId.startsWith("cr:"))
                ? existingId
                : ("cr:" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        String fileBase = id.replace(":", "_");
        long now = System.currentTimeMillis();
        String safeTitle = (title == null || title.trim().isEmpty()) ? "Mi sticker" : title.trim();

        try {
            JSONObject wrapper = new JSONObject();
            wrapper.put("id", id);
            wrapper.put("title", safeTitle);
            wrapper.put("updatedAt", now);
            wrapper.put("canvas", new JSONObject(canvasJson));
            writeStringToFile(new File(creationsDir, fileBase + ".json"), wrapper.toString());

            if (thumbnail != null) {
                File pngFile = new File(creationsDir, fileBase + ".png");
                try (FileOutputStream fos = new FileOutputStream(pngFile)) {
                    thumbnail.compress(Bitmap.CompressFormat.PNG, 95, fos);
                }
            }
            return id;
        } catch (Exception e) {
            return null;
        }
    }

    public String loadCreationCanvasJson(String id) {
        if (id == null) return null;
        String fileBase = id.replace(":", "_");
        File f = new File(creationsDir, fileBase + ".json");
        if (!f.exists()) return null;
        try {
            JSONObject wrapper = new JSONObject(readFileToString(f));
            JSONObject canvas = wrapper.optJSONObject("canvas");
            return canvas != null ? canvas.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    public Bitmap loadCreationThumbnail(String id) {
        if (id == null) return null;
        String fileBase = id.replace(":", "_");
        File f = new File(creationsDir, fileBase + ".png");
        if (!f.exists()) return null;
        try {
            return BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Exception e) {
            return null;
        }
    }

    public boolean deleteCreation(String id) {
        if (id == null) return false;
        String fileBase = id.replace(":", "_");
        boolean ok = new File(creationsDir, fileBase + ".json").delete();
        new File(creationsDir, fileBase + ".png").delete();
        Set<String> favs = getFavoriteIds();
        if (favs.remove(id)) {
            prefs.edit().putStringSet(PREF_FAVORITES, favs).apply();
        }
        return ok;
    }

    // ---------- Borrador automático ----------
    public void saveDraft(String canvasJson) {
        if (canvasJson == null || canvasJson.isEmpty()) return;
        try {
            writeStringToFile(draftFile, canvasJson);
        } catch (Exception ignored) {}
    }

    public String loadDraft() {
        if (!draftFile.exists()) return null;
        try {
            return readFileToString(draftFile);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- Plantillas de Etiquetas ----------
    public String buildLabelTemplateJson(String templateKey) {
        try {
            JSONObject root = new JSONObject();
            JSONArray layers = new JSONArray();
            String frame = "ROUND_SOLID";

            if ("cuaderno".equals(templateKey)) {
                frame = "ROUND_SOLID";
                String starSvg = readStarterSvg("estrella_feliz");
                if (starSvg != null) {
                    layers.put(makeSvgLayer(starSvg, 0.22f, 0.50f, 0.28f));
                }
                layers.put(makeTextLayer("CUADERNO DE", 0.60f, 0.36f, 0.085f, 0));
                layers.put(makeTextLayer("AMALIA", 0.60f, 0.56f, 0.145f, 2));
                layers.put(makeTextLayer("MATERIA: _______", 0.60f, 0.74f, 0.068f, 0));
            } else if ("hecho_por".equals(templateKey)) {
                frame = "ROUND_DASHED";
                String heartSvg = readStarterSvg("corazon_kawaii");
                if (heartSvg != null) {
                    layers.put(makeSvgLayer(heartSvg, 0.50f, 0.33f, 0.36f));
                }
                layers.put(makeTextLayer("HECHO POR", 0.50f, 0.63f, 0.095f, 0));
                layers.put(makeTextLayer("AMALIA", 0.50f, 0.78f, 0.145f, 2));
            } else if ("mi_lista".equals(templateKey)) {
                frame = "ROUND_SOLID";
                layers.put(makeTextLayer("MI LISTA", 0.50f, 0.20f, 0.12f, 2));
                layers.put(makeTextLayer("[ ] ________________", 0.50f, 0.40f, 0.078f, 0));
                layers.put(makeTextLayer("[ ] ________________", 0.50f, 0.58f, 0.078f, 0));
                layers.put(makeTextLayer("[ ] ________________", 0.50f, 0.76f, 0.078f, 0));
            } else if ("propiedad".equals(templateKey)) {
                frame = "ROUND_DASHED";
                layers.put(makeTextLayer("ETIQUETA", 0.50f, 0.30f, 0.095f, 2));
                layers.put(makeTextLayer("MIS COLORES", 0.50f, 0.55f, 0.12f, 0));
                layers.put(makeTextLayer("AMALIA", 0.50f, 0.75f, 0.09f, 0));
            } else if ("feliz_dia".equals(templateKey)) {
                frame = "CLOUD_DASHED";
                String cupSvg = readStarterSvg("cupcake");
                if (cupSvg != null) {
                    layers.put(makeSvgLayer(cupSvg, 0.50f, 0.36f, 0.42f));
                }
                layers.put(makeTextLayer("¡FELIZ DÍA!", 0.50f, 0.72f, 0.135f, 0));
            } else {
                frame = "ROUND_DASHED";
                layers.put(makeTextLayer("RECADO", 0.50f, 0.28f, 0.11f, 2));
                layers.put(makeTextLayer("Toca para escribir", 0.50f, 0.58f, 0.09f, 0));
            }

            root.put("frame", frame);
            root.put("layers", layers);
            root.put("strokes", new JSONArray());
            return root.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject makeSvgLayer(String svg, float cx, float cy, float scale) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", "SVG");
        o.put("svg", svg);
        o.put("cx", cx);
        o.put("cy", cy);
        o.put("scale", scale);
        o.put("rotation", 0.0);
        o.put("flipX", false);
        return o;
    }

    private JSONObject makeTextLayer(String text, float cx, float cy, float scale, int style) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", "TEXT");
        o.put("text", text);
        o.put("textStyle", style);
        o.put("cx", cx);
        o.put("cy", cy);
        o.put("scale", scale);
        o.put("rotation", 0.0);
        o.put("flipX", false);
        return o;
    }

    private static String readStreamToString(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readFileToString(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            return readStreamToString(fis);
        }
    }

    private static void writeStringToFile(File f, String content) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
