package com.amalia.stickers;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;

public class ImageProcessor {

    public static final int WIDTH = 384;
    private static final int MAX_HEIGHT = 1000;

    public static class Result {
        public final Bitmap bitmap;
        public final int mode;
        public final boolean isPhoto;
        public final String label;
        public final boolean isBlank;

        Result(Bitmap bitmap, int mode, boolean isPhoto, String label, boolean isBlank) {
            this.bitmap = bitmap;
            this.mode = mode;
            this.isPhoto = isPhoto;
            this.label = label;
            this.isBlank = isBlank;
        }
    }

    public static Result createSampleResult() {
        Bitmap bmp = Bitmap.createBitmap(WIDTH, 140, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setColor(Color.BLACK);
        border.setStrokeWidth(5f);
        border.setPathEffect(new DashPathEffect(new float[]{12f, 8f}, 0f));
        c.drawRect(14, 14, WIDTH - 14, 126, border);

        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.BLACK);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(36f);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText("PRUEBA OK ★", WIDTH / 2f, 83f, text);

        return new Result(bmp, 0x01, false, "Auto: Prueba lista", false);
    }

    public static Bitmap decodeFromUri(ContentResolver cr, Uri uri) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("No se pudo abrir la imagen");
            BitmapFactory.decodeStream(in, null, opts);
        }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            throw new IOException("Archivo de imagen inválido");
        }

        int sample = 1;
        while ((opts.outWidth / sample) > 1200 || (opts.outHeight / sample) > 1200) {
            sample *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;

        Bitmap bmp;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("No se pudo leer la imagen");
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) throw new IOException("No se pudo decodificar la imagen");

        int rotation = 0;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) {
                ExifInterface exif = new ExifInterface(in);
                int orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                );
                if (orientation == ExifInterface.ORIENTATION_ROTATE_90) rotation = 90;
                else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) rotation = 180;
                else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) rotation = 270;
            }
        } catch (Exception ignored) {}

        if (rotation != 0) {
            Matrix m = new Matrix();
            m.postRotate(rotation);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        }
        return bmp;
    }

    public static Result process(Bitmap src, boolean isCanvas) {
        return process(src, isCanvas, false, 100);
    }

    public static Result process(Bitmap src, boolean isCanvas, boolean hasPhotoLayer, int widthPercent) {
        int safePct = Math.max(40, Math.min(100, widthPercent));
        int srcW = src.getWidth();
        int srcH = src.getHeight();

        if (isCanvas && !hasPhotoLayer) {
            int[] px = new int[srcW * srcH];
            src.getPixels(px, 0, srcW, 0, 0, srcW, srcH);
            int minX = srcW, minY = srcH, maxX = -1, maxY = -1;
            for (int y = 0; y < srcH; y++) {
                int row = y * srcW;
                for (int x = 0; x < srcW; x++) {
                    int c = px[row + x];
                    int lum = Math.round(0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c));
                    if (lum < 215) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX < minX || maxY < minY) {
                Bitmap blank = Bitmap.createBitmap(WIDTH, 100, Bitmap.Config.ARGB_8888);
                blank.eraseColor(Color.WHITE);
                return new Result(blank, 0x01, false, "Lienzo vacío", true);
            }

            int sx = Math.max(0, minX - 6);
            int sy = Math.max(0, minY - 6);
            int ex = Math.min(srcW, maxX + 7);
            int ey = Math.min(srcH, maxY + 7);
            int sw = Math.max(1, ex - sx);
            int sh = Math.max(1, ey - sy);

            int pad = 6;
            int targetMaxW = Math.max(120, Math.round((WIDTH - pad * 2) * (safePct / 100f)));
            int drawW = targetMaxW;
            int drawH = Math.max(1, Math.round(sh * (targetMaxW / (float) sw)));
            int maxAllowedH = MAX_HEIGHT - pad * 2;
            if (drawH > maxAllowedH) {
                drawH = maxAllowedH;
                drawW = Math.max(1, Math.round(sw * (drawH / (float) sh)));
            }
            int finalH = drawH + pad * 2;
            int drawX = Math.round((WIDTH - drawW) / 2f);

            Bitmap out = Bitmap.createBitmap(WIDTH, finalH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(Color.WHITE);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(src, new Rect(sx, sy, ex, ey), new Rect(drawX, pad, drawX + drawW, pad + drawH), p);

            int[] outPx = new int[WIDTH * finalH];
            out.getPixels(outPx, 0, WIDTH, 0, 0, WIDTH, finalH);
            for (int i = 0; i < outPx.length; i++) {
                int col = outPx[i];
                int lum = Math.round(0.299f * Color.red(col) + 0.587f * Color.green(col) + 0.114f * Color.blue(col));
                outPx[i] = lum < 185 ? Color.BLACK : Color.WHITE;
            }
            out.setPixels(outPx, 0, WIDTH, 0, 0, WIDTH, finalH);
            String szLabel = safePct < 68 ? "Chico" : (safePct < 90 ? "Mediano" : "Grande");
            return new Result(out, 0x01, false, "Trazo nítido · " + szLabel, false);
        }

        // Análisis en copia ligera (<= 768 px)
        float scale = Math.min(1f, 768f / Math.max(srcW, srcH));
        int tw = Math.max(1, Math.round(srcW * scale));
        int th = Math.max(1, Math.round(srcH * scale));
        Bitmap thumb = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas tc = new Canvas(thumb);
        tc.drawColor(Color.WHITE);
        tc.drawBitmap(src, new Rect(0, 0, srcW, srcH), new Rect(0, 0, tw, th), new Paint(Paint.FILTER_BITMAP_FLAG));

        int total = tw * th;
        int[] tpx = new int[total];
        thumb.getPixels(tpx, 0, tw, 0, 0, tw, th);
        thumb.recycle();

        int[] rawLum = new int[total];
        int[] rawSat = new int[total];
        int[] rawHist = new int[256];
        int highSatCount = 0;
        int borderTotal = 0;
        int borderWhite = 0;

        for (int y = 0; y < th; y++) {
            for (int x = 0; x < tw; x++) {
                int idx = y * tw + x;
                int col = tpx[idx];
                int a = Color.alpha(col);
                int r = a < 128 ? 255 : Color.red(col);
                int g = a < 128 ? 255 : Color.green(col);
                int b = a < 128 ? 255 : Color.blue(col);
                int lum = Math.round(0.299f * r + 0.587f * g + 0.114f * b);
                int sat = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                rawLum[idx] = lum;
                rawSat[idx] = sat;
                rawHist[lum]++;
                if (sat > 45) highSatCount++;
                if (x < 2 || x >= tw - 2 || y < 2 || y >= th - 2) {
                    borderTotal++;
                    if (lum > 228 && sat < 25) borderWhite++;
                }
            }
        }

        int acc = 0;
        int paperLevel = 255;
        double target92 = total * 0.92;
        for (int v = 0; v < 256; v++) {
            acc += rawHist[v];
            if (acc >= target92) {
                paperLevel = v;
                break;
            }
        }

        double highSatRatio = highSatCount / (double) total;
        double borderLightRatio = borderTotal > 0 ? borderWhite / (double) borderTotal : 0;
        float gain = (paperLevel >= 175 && paperLevel < 248 && highSatRatio < 0.12)
                ? (255f / paperLevel)
                : 1f;

        int normLight = 0, normMid = 0;
        for (int idx = 0; idx < total; idx++) {
            int nl = Math.min(255, Math.round(rawLum[idx] * gain));
            if (nl > 220) normLight++;
            else if (nl >= 70 && nl <= 200) normMid++;
        }
        double normLightRatio = normLight / (double) total;
        double normMidRatio = normMid / (double) total;

        boolean isLineArt = !hasPhotoLayer && (
                (highSatRatio < 0.08 && normMidRatio < 0.28)
                        || (normLightRatio > 0.68 && normMidRatio < 0.18 && highSatRatio < 0.22));

        int sx = 0, sy = 0, ex = srcW, ey = srcH;
        boolean shouldCrop = isLineArt || borderLightRatio > 0.90;
        if (shouldCrop) {
            int minX = tw, minY = th, maxX = -1, maxY = -1;
            for (int y = 0; y < th; y++) {
                for (int x = 0; x < tw; x++) {
                    int idx = y * tw + x;
                    boolean content = isLineArt
                            ? Math.min(255, Math.round(rawLum[idx] * gain)) < 205
                            : (rawLum[idx] < 228 || rawSat[idx] >= 25);
                    if (content) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX >= minX && maxY >= minY) {
                sx = Math.max(0, (int) Math.floor(minX / scale));
                sy = Math.max(0, (int) Math.floor(minY / scale));
                ex = Math.min(srcW, (int) Math.ceil((maxX + 1) / scale));
                ey = Math.min(srcH, (int) Math.ceil((maxY + 1) / scale));
            }
        }
        int sw = Math.max(1, ex - sx);
        int sh = Math.max(1, ey - sy);

        int pad = isLineArt ? 6 : 0;
        int availW = Math.max(120, Math.round((WIDTH - pad * 2) * (safePct / 100f)));
        int drawW = availW;
        int drawH = Math.max(1, Math.round(sh * (availW / (float) sw)));
        if (drawH > MAX_HEIGHT - pad * 2) {
            drawH = MAX_HEIGHT - pad * 2;
            drawW = Math.max(1, Math.round(sw * (drawH / (float) sh)));
        }
        int finalH = drawH + pad * 2;
        int drawX = Math.round((WIDTH - drawW) / 2f);

        Bitmap out = Bitmap.createBitmap(WIDTH, finalH, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        oc.drawColor(Color.WHITE);
        oc.drawBitmap(src, new Rect(sx, sy, ex, ey), new Rect(drawX, pad, drawX + drawW, pad + drawH), new Paint(Paint.FILTER_BITMAP_FLAG));

        int nPix = WIDTH * finalH;
        int[] outPx = new int[nPix];
        out.getPixels(outPx, 0, WIDTH, 0, 0, WIDTH, finalH);

        if (isLineArt) {
            int[] lumArr = new int[nPix];
            int[] hist = new int[256];
            for (int p = 0; p < nPix; p++) {
                int col = outPx[p];
                int a = Color.alpha(col);
                float raw = a < 128 ? 255f : (0.299f * Color.red(col) + 0.587f * Color.green(col) + 0.114f * Color.blue(col));
                int v = Math.min(255, Math.round(raw * gain));
                lumArr[p] = v;
                hist[v]++;
            }

            int otsu = computeOtsu(hist, nPix);
            long inkSum = 0, inkCount = 0;
            for (int v = 0; v < otsu; v++) {
                inkSum += (long) v * hist[v];
                inkCount += hist[v];
            }
            double inkMean = inkCount > 0 ? inkSum / (double) inkCount : 0;
            int thresh = inkMean < 55
                    ? Math.max(95, Math.min(130, otsu))
                    : Math.max(145, Math.min(205, otsu + 15));

            boolean[] mask = new boolean[nPix];
            int darkCount = 0;
            for (int p = 0; p < nPix; p++) {
                if (lumArr[p] < thresh) {
                    mask[p] = true;
                    darkCount++;
                }
            }

            boolean thicken = (darkCount / (double) nPix) < 0.25;
            for (int y = 0; y < finalH; y++) {
                int row = y * WIDTH;
                for (int x = 0; x < WIDTH; x++) {
                    int p = row + x;
                    boolean isBlack = thicken
                            ? (mask[p] || (x > 0 && mask[p - 1]) || (y > 0 && mask[p - WIDTH]))
                            : mask[p];
                    outPx[p] = isBlack ? Color.BLACK : Color.WHITE;
                }
            }
            out.setPixels(outPx, 0, WIDTH, 0, 0, WIDTH, finalH);
            return new Result(out, 0x01, false, "Auto: Dibujo / logo", false);
        } else {
            float[] buf = new float[nPix];
            for (int p = 0; p < nPix; p++) {
                int col = outPx[p];
                int a = Color.alpha(col);
                float lum = a < 128 ? 255f : (0.299f * Color.red(col) + 0.587f * Color.green(col) + 0.114f * Color.blue(col));
                buf[p] = lum >= 252f ? 255f : (float) (Math.pow(lum / 255.0, 0.85) * 255.0);
            }
            for (int y = 0; y < finalH; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int p = y * WIDTH + x;
                    float oldVal = buf[p];
                    float newVal = oldVal < 128f ? 0f : 255f;
                    buf[p] = newVal;
                    float err = (oldVal - newVal) / 8f;
                    if (x + 1 < WIDTH) buf[p + 1] += err;
                    if (x + 2 < WIDTH) buf[p + 2] += err;
                    if (y + 1 < finalH) {
                        if (x - 1 >= 0) buf[p + WIDTH - 1] += err;
                        buf[p + WIDTH] += err;
                        if (x + 1 < WIDTH) buf[p + WIDTH + 1] += err;
                    }
                    if (y + 2 < finalH) buf[p + WIDTH * 2] += err;
                }
            }
            for (int p = 0; p < nPix; p++) {
                outPx[p] = buf[p] < 128f ? Color.BLACK : Color.WHITE;
            }
            out.setPixels(outPx, 0, WIDTH, 0, 0, WIDTH, finalH);
            return new Result(out, 0x00, true, "Auto: Foto / sombreado", false);
        }
    }

    private static int computeOtsu(int[] hist, int total) {
        double sum = 0;
        for (int t = 0; t < 256; t++) {
            sum += (double) t * hist[t];
        }
        double sumB = 0;
        double wB = 0;
        double maxVar = -1;
        int threshold = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            double wF = total - wB;
            if (wF == 0) break;
            sumB += (double) t * hist[t];
            double mB = sumB / wB;
            double mF = (sum - sumB) / wF;
            double between = wB * wF * (mB - mF) * (mB - mF);
            if (between > maxVar) {
                maxVar = between;
                threshold = t;
            }
        }
        return threshold;
    }
}
