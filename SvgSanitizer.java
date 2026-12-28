package com.amalia.stickers;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Extrae y limpia cualquier SVG antes de mostrarlo o guardarlo.
 * Evita etiquetas peligrosas, enlaces externos, scripts o HTML oculto.
 */
public class SvgSanitizer {

    private static final int MAX_SVG_CHARS = 80000;

    private static final Set<String> ALLOWED_TAGS = new HashSet<>(Arrays.asList(
            "svg", "g", "path", "circle", "ellipse", "rect", "polygon",
            "polyline", "line", "text", "tspan", "defs", "clippath", "title"
    ));

    private static final Pattern SVG_EXTRACT = Pattern.compile(
            "<svg[\\s\\S]*?</svg>", Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CODE_FENCE = Pattern.compile(
            "```(?:svg|xml)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE
    );

    public static String sanitize(String raw) {
        if (raw == null) return null;
        String work = raw.trim();
        Matcher fence = CODE_FENCE.matcher(work);
        if (fence.find()) {
            work = fence.group(1).trim();
        }
        Matcher m = SVG_EXTRACT.matcher(work);
        if (!m.find()) {
            return null;
        }
        String svg = m.group(0).trim();
        if (svg.length() > MAX_SVG_CHARS) {
            return null;
        }
        String upper = svg.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) {
            return null;
        }

        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(false);
            dbf.setExpandEntityReferences(false);
            safeSetFeature(dbf, "http://apache.org/xml/features/disallow-doctype-decl", true);
            safeSetFeature(dbf, "http://xml.org/sax/features/external-general-entities", false);
            safeSetFeature(dbf, "http://xml.org/sax/features/external-parameter-entities", false);
            safeSetFeature(dbf, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);

            DocumentBuilder builder = dbf.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(svg)));
            Element root = doc.getDocumentElement();
            if (root == null || !"svg".equalsIgnoreCase(root.getTagName())) {
                return null;
            }

            if (!root.hasAttribute("xmlns")) {
                root.setAttribute("xmlns", "http://www.w3.org/2000/svg");
            }
            if (!root.hasAttribute("viewBox")) {
                root.setAttribute("viewBox", "0 0 400 400");
            }
            if (!root.hasAttribute("width")) {
                root.setAttribute("width", "400");
            }
            if (!root.hasAttribute("height")) {
                root.setAttribute("height", "400");
            }

            cleanNode(root);

            TransformerFactory tf = TransformerFactory.newInstance();
            Transformer t = tf.newTransformer();
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            t.setOutputProperty(OutputKeys.INDENT, "no");
            StringWriter sw = new StringWriter();
            t.transform(new DOMSource(doc), new StreamResult(sw));
            String out = sw.toString().trim();
            if (!out.contains("<svg") || !out.contains("</svg>")) {
                return null;
            }
            return compactKeepComments(out);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Compacta espacios y saltos innecesarios, pero conserva comentarios cortos
     * (<!-- Ojos -->, <!-- Cola -->) porque ayudan a Gemini Helium a editar mejor.
     */
    public static String compactKeepComments(String svg) {
        if (svg == null) return "";
        String s = svg.replace("\r\n", "\n").replace("\r", "\n");
        s = s.replaceAll("[ \\t]+", " ");
        s = s.replaceAll(">\\s+<", "><");
        return s.trim();
    }

    private static void safeSetFeature(DocumentBuilderFactory dbf, String name, boolean val) {
        try {
            dbf.setFeature(name, val);
        } catch (Exception ignored) {
            // Algunas implementaciones XML de Android no soportan todos los flags de Xerces
        }
    }

    private static void cleanNode(Element el) {
        // Limpiar atributos peligrosos
        NamedNodeMap attrs = el.getAttributes();
        if (attrs != null) {
            for (int i = attrs.getLength() - 1; i >= 0; i--) {
                Node attr = attrs.item(i);
                String name = attr.getNodeName();
                String lowName = name.toLowerCase(Locale.ROOT);
                String val = attr.getNodeValue() == null ? "" : attr.getNodeValue().trim();
                String lowVal = val.toLowerCase(Locale.ROOT);

                if (lowName.startsWith("on")) {
                    el.removeAttribute(name);
                    continue;
                }
                if (lowName.equals("href") || lowName.endsWith(":href")) {
                    if (!val.startsWith("#")) {
                        el.removeAttribute(name);
                        continue;
                    }
                }
                if (lowVal.contains("javascript:") || lowVal.contains("http://")
                        || lowVal.contains("https://") || lowVal.contains("data:")
                        || lowVal.contains("expression(")) {
                    // Permitir únicamente el namespace estándar SVG
                    if (!(lowName.equals("xmlns") && lowVal.equals("http://www.w3.org/2000/svg"))) {
                        el.removeAttribute(name);
                    }
                }
            }
        }

        // Recorrer hijos en orden inverso para poder eliminar nodos prohibidos
        NodeList children = el.getChildNodes();
        for (int i = children.getLength() - 1; i >= 0; i--) {
            Node child = children.item(i);
            short type = child.getNodeType();
            if (type == Node.ELEMENT_NODE) {
                Element ce = (Element) child;
                String tag = ce.getTagName().toLowerCase(Locale.ROOT);
                int colon = tag.indexOf(':');
                if (colon >= 0) tag = tag.substring(colon + 1);
                if (!ALLOWED_TAGS.contains(tag)) {
                    el.removeChild(ce);
                } else {
                    cleanNode(ce);
                }
            } else if (type == Node.COMMENT_NODE) {
                String txt = child.getNodeValue() == null ? "" : child.getNodeValue().trim();
                if (txt.length() > 60) {
                    el.removeChild(child);
                }
            } else if (type == Node.PROCESSING_INSTRUCTION_NODE) {
                el.removeChild(child);
            }
        }
    }
}
