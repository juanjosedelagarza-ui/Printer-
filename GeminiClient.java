package com.amalia.stickers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Cliente REST ligero para la API de Gemini (sin dependencias externas).
 * Usa por defecto gemini-helium en thinking minimal, con filtros de seguridad
 * estrictos e instrucciones fijas infantiles para generar/editar SVG térmico.
 */
public class GeminiClient {

    public static final String DEFAULT_MODEL = "gemini-helium";
    public static final String DEFAULT_THINKING = "MINIMAL";

    private static final String SYSTEM_INSTRUCTION =
            "Eres un ilustrador infantil que crea stickers para una niña de 7 años "
            + "para imprimir en una impresora térmica blanco y negro (57 mm). "
            + "SEGURIDAD OBLIGATORIA: Solo dibuja contenido alegre, tierno, escolar o cotidiano "
            + "apto para niños pequeños. Si el usuario pide algo sexual, violento, con armas, "
            + "drogas, alcohol, insultos, gestos ofensivos (como el dedo medio), sangre, miedo extremo "
            + "o cualquier tema inapropiado para niños, NO dibujes nada y responde únicamente: "
            + "BLOCKED: Probemos con otro dibujo bonito. "
            + "FORMATO OBLIGATORIO: Devuelve únicamente código SVG válido (viewBox="0 0 400 400"), "
            + "sin explicaciones, sin texto fuera del SVG y sin bloques de markdown. "
            + "Usa fondo blanco #FFFFFF, trazos negros sólidos gruesos (#000000, stroke-width="6" o más, "
            + "stroke-linecap="round" stroke-linejoin="round"), sin grises, sin degradados, "
            + "sin filtros, sin imágenes externas, sin scripts y SIN dibujar marco punteado alrededor "
            + "(la app agrega el marco de corte por su cuenta). "
            + "Organiza las partes dentro de un <g> con comentarios cortos en español "
            + "(ej. <!-- Cabeza -->, <!-- Ojos -->, <!-- Cola -->) y usa fill="#FFFFFF" cuando "
            + "necesites tapar líneas traseras limpiamente. "
            + "Si te envían un SVG previo junto con una instrucción de cambio, modifica ÚNICAMENTE "
            + "lo pedido conservando el resto del personaje y su posición.";

    public static class Result {
        public final boolean ok;
        public final boolean blocked;
        public final String svg;
        public final String message;

        private Result(boolean ok, boolean blocked, String svg, String message) {
            this.ok = ok;
            this.blocked = blocked;
            this.svg = svg;
            this.message = message;
        }

        public static Result success(String svg) {
            return new Result(true, false, svg, "OK");
        }

        public static Result blocked(String msg) {
            return new Result(false, true, null, msg);
        }

        public static Result error(String msg) {
            return new Result(false, false, null, msg);
        }
    }

    public static Result generateOrEditSvg(
            String apiKey,
            String model,
            String thinkingLevel,
            String userPrompt,
            String previousSvg
    ) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return Result.error("Primero agrega tu API key de Gemini en Ajustes para papás.");
        }
        String safePrompt = userPrompt == null ? "" : userPrompt.trim();
        String localBlock = SafetyFilter.checkPrompt(safePrompt);
        if (localBlock != null) {
            return Result.blocked(localBlock);
        }

        String safeModel = (model == null || model.trim().isEmpty()) ? DEFAULT_MODEL : model.trim();
        String safeThink = (thinkingLevel == null || thinkingLevel.trim().isEmpty()) ? DEFAULT_THINKING : thinkingLevel.trim();

        String combinedPrompt;
        if (previousSvg != null && !previousSvg.trim().isEmpty()) {
            String compact = SvgSanitizer.compactKeepComments(previousSvg);
            combinedPrompt = "Aquí está el SVG actual que quiero editar:\n"
                    + compact
                    + "\n\nAplica este cambio respetando todo lo demás: "
                    + safePrompt;
        } else {
            combinedPrompt = "Dibuja en SVG estilo libro para colorear: " + safePrompt;
        }

        Result firstTry = callApi(apiKey.trim(), safeModel, safeThink, combinedPrompt, true);
        if (!firstTry.ok && !firstTry.blocked && firstTry.message != null
                && firstTry.message.contains("RETRY_NO_THINK")) {
            return callApi(apiKey.trim(), safeModel, safeThink, combinedPrompt, false);
        }
        return firstTry;
    }

    private static Result callApi(
            String apiKey,
            String model,
            String thinkingLevel,
            String combinedPrompt,
            boolean includeThinking
    ) {
        HttpURLConnection conn = null;
        try {
            String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + model + ":generateContent?key=" + apiKey;
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            JSONObject body = new JSONObject();

            JSONObject sysPart = new JSONObject().put("text", SYSTEM_INSTRUCTION);
            body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(sysPart)));

            JSONObject userPart = new JSONObject().put("text", combinedPrompt);
            JSONObject userMsg = new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(userPart));
            body.put("contents", new JSONArray().put(userMsg));

            JSONObject genCfg = new JSONObject();
            genCfg.put("maxOutputTokens", 4096);
            genCfg.put("temperature", 0.4);
            if (includeThinking) {
                JSONObject thinkObj = new JSONObject();
                thinkObj.put("thinkingLevel", thinkingLevel);
                genCfg.put("thinkingConfig", thinkObj);
            }
            body.put("generationConfig", genCfg);

            JSONArray safety = new JSONArray();
            String[] cats = new String[]{
                    "HARM_CATEGORY_HARASSMENT",
                    "HARM_CATEGORY_HATE_SPEECH",
                    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                    "HARM_CATEGORY_DANGEROUS_CONTENT"
            };
            for (String cat : cats) {
                safety.put(new JSONObject()
                        .put("category", cat)
                        .put("threshold", "BLOCK_LOW_AND_ABOVE"));
            }
            body.put("safetySettings", safety);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String rawResp = readAll(stream);

            if (code == 400 && includeThinking && rawResp.toLowerCase().contains("thinking")) {
                return Result.error("RETRY_NO_THINK");
            }
            if (code < 200 || code >= 300) {
                String detail = extractErrorMessage(rawResp);
                if (code == 401 || code == 403) {
                    return Result.error("Revisa tu API key de Gemini en Ajustes para papás.");
                }
                if (code == 429) {
                    return Result.error("Se alcanzó el límite temporal de Gemini. Intenta en un minuto.");
                }
                return Result.error("Error de Gemini (" + code + "): " + detail);
            }

            JSONObject json = new JSONObject(rawResp);
            if (json.has("promptFeedback")) {
                JSONObject pf = json.getJSONObject("promptFeedback");
                String blockReason = pf.optString("blockReason", "");
                if (!blockReason.isEmpty() && !"BLOCK_REASON_UNSPECIFIED".equals(blockReason)) {
                    return Result.blocked("¡Probemos con otra idea más bonita para tu sticker!");
                }
            }

            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                return Result.blocked("No pude dibujar eso. ¡Probemos con otra idea!");
            }
            JSONObject first = candidates.getJSONObject(0);
            String finish = first.optString("finishReason", "");
            if ("SAFETY".equals(finish) || "PROHIBITED_CONTENT".equals(finish) || "BLOCKLIST".equals(finish)) {
                return Result.blocked("¡Probemos con otra idea más bonita para tu sticker!");
            }

            JSONObject content = first.optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            StringBuilder sb = new StringBuilder();
            if (parts != null) {
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p != null && p.has("text") && !p.optBoolean("thought", false)) {
                        sb.append(p.optString("text", ""));
                    }
                }
            }

            String text = sb.toString().trim();
            if (text.toUpperCase().startsWith("BLOCKED")) {
                return Result.blocked("¡Probemos con otro dibujo bonito!");
            }
            String cleanSvg = SvgSanitizer.sanitize(text);
            if (cleanSvg == null) {
                return Result.error("La IA no devolvió un dibujo válido. Intenta describirlo más sencillo.");
            }
            return Result.success(cleanSvg);
        } catch (java.net.UnknownHostException e) {
            return Result.error("Sin internet. Revisa la conexión Wi-Fi de la tablet.");
        } catch (java.net.SocketTimeoutException e) {
            return Result.error("Gemini tardó mucho en responder. Intenta de nuevo.");
        } catch (Exception e) {
            return Result.error("No se pudo conectar con Gemini: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractErrorMessage(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            JSONObject err = o.optJSONObject("error");
            if (err != null) return err.optString("message", raw);
        } catch (Exception ignored) {}
        return raw.length() > 140 ? raw.substring(0, 140) : raw;
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
