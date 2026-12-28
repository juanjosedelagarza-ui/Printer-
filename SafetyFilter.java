package com.amalia.stickers;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Filtro local previo a llamar a la API de Gemini.
 * Bloquea insultos, lenguaje vulgar, connotación sexual y violencia evidente
 * antes de gastar tokens.
 */
public class SafetyFilter {

    private static final Set<String> BLOCKED_WORDS = new HashSet<>(Arrays.asList(
            // Connotación sexual / adultos (ES / EN)
            "sexo", "sexual", "sexy", "porno", "pornografia", "pornografico",
            "desnudo", "desnuda", "desnudos", "desnudas", "encuerado", "encuerada",
            "pene", "pito", "verga", "polla", "vagina", "panocha", "tetas",
            "chichis", "nalgas", "culo", "trasero", "coger", "coito", "erotico",
            "erotica", "fetichismo", "orgasmo", "masturbar", "condon", "lenceria",
            "prostituta", "puta", "puto", "zorra", "caliente", "cachondo", "cachonda",
            "sex", "nude", "naked", "porn", "nsfw", "erotic", "boobs", "boob",
            "penis", "dick", "cock", "pussy", "vagina", "nipple", "dildo",
            "condom", "fetish", "bikini", "underwear", "lingerie", "horny",
            // Insultos y groserías (ES / EN)
            "pendejo", "pendeja", "chingar", "chingada", "chingon", "cabron",
            "cabrona", "pinche", "madre", "vergas", "mierda", "joder", "coño",
            "culero", "culera", "maricon", "joto", "puñetas", "idiota", "imbecil",
            "estupido", "estupida", "maldito", "maldita", "perra", "bastardo",
            "fuck", "fucking", "shit", "bitch", "asshole", "bastard", "slut",
            "whore", "cunt", "faggot", "retard", "stfu",
            // Violencia / armas / drogas / alcohol / autolesión
            "pistola", "arma", "armas", "rifle", "escopeta", "balazo", "balas",
            "cuchillo", "navaja", "puñal", "sangre", "sangriento", "matar",
            "asesinar", "asesino", "cadaver", "muerto", "suicidio", "suicidarse",
            "ahorcar", "cortarse", "droga", "drogas", "cocaina", "marihuana",
            "mota", "heroina", "borracho", "alcohol", "cerveza", "vodka", "whisky",
            "cigarro", "fumar", "bomba", "explosivo", "terrorista",
            "gun", "rifle", "weapon", "knife", "blood", "gore", "kill", "murder",
            "suicide", "selfharm", "cocaine", "weed", "heroin", "drunk", "beer",
            "vodka", "bomb", "terrorist", "cigarette", "smoking", "devil", "demon"
    ));

    // Allow-list guard so innocuous words like "madre" won't block "día de la madre"
    private static final List<String> SAFE_PHRASES_WHITELIST = Arrays.asList(
            "dia de la madre", "mama y papa", "mi madre", "con mi madre"
    );

    private static final List<String> BLOCKED_PHRASES = Arrays.asList(
            "dedo medio",
            "dedo de en medio",
            "dedo de enmedio",
            "groseria",
            "middle finger",
            "flip off",
            "blowjob",
            "handjob",
            "send nudes",
            "only fans",
            "onlyfans",
            "strip club",
            "sexy girl",
            "sexy boy",
            "sin ropa",
            "en ropa interior",
            "en calzones",
            "en tanga",
            "en bikini",
            "haciendo el amor",
            "chinga tu",
            "vete a la",
            "hijo de",
            "hija de",
            "me vale",
            "no mames",
            "con la pistola",
            "con cuchillo",
            "sacar sangre",
            "hacerse daño",
            "hacerse dano"
    );

    public static String normalize(String input) {
        if (input == null) return "";
        String lower = input.toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String noMarks = nfd.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return noMarks.replaceAll("[^a-z0-9 ]+", " ").replaceAll("\\s+", " ").trim();
    }

    /**
     * @return null si la frase es apta; o un mensaje amigable si se bloqueó.
     */
    public static String checkPrompt(String prompt) {
        String norm = normalize(prompt);
        if (norm.isEmpty()) {
            return "Escribe primero qué te gustaría dibujar.";
        }
        String scrubbed = norm;
        for (String safe : SAFE_PHRASES_WHITELIST) {
            scrubbed = scrubbed.replace(safe, " ");
        }
        for (String phrase : BLOCKED_PHRASES) {
            String pNorm = normalize(phrase);
            if (!pNorm.isEmpty() && (" " + scrubbed + " ").contains(" " + pNorm + " ")) {
                return "Ese pedido no es adecuado para Stickers PD01. ¡Probemos con otro dibujo bonito!";
            }
        }
        String[] tokens = scrubbed.split(" ");
        for (String t : tokens) {
            if (t.isEmpty()) continue;
            if ("madre".equals(t)) continue; // Solo se bloquea en frases ofensivas
            if (BLOCKED_WORDS.contains(t)) {
                return "Ese pedido no es adecuado para Stickers PD01. ¡Probemos con otro dibujo bonito!";
            }
        }
        return null;
    }

    /**
     * Revisa texto libre antes de añadirlo o si la IA lo devuelve.
     */
    public static boolean isSafeText(String text) {
        return checkPrompt(text) == null;
    }
}
