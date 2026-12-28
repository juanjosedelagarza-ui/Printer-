#!/usr/bin/env python3
"""Descarga los SVG negros de OpenMoji (solo las 8 carpetas aprobadas),
aplica filtros infantiles desde scripts/openmoji_exclusions.json,
agrega palabras clave en español para búsqueda y genera
app/src/main/assets/openmoji/index.json + svg/*.svg.
"""

import argparse
import io
import json
import os
import re
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
from collections import Counter

REPO_URL = "https://github.com/hfg-gmuend/openmoji.git"
TAR_URLS = [
    "https://github.com/hfg-gmuend/openmoji/archive/refs/heads/master.tar.gz",
    "https://github.com/hfg-gmuend/openmoji/archive/refs/heads/main.tar.gz",
]

GROUP_ALIASES = {
    "smiley-emotion": "smileys-emotion",
    "smileys-emotion": "smileys-emotion",
    "animales-nature": "animals-nature",
    "animals-nature": "animals-nature",
    "people-body": "people-body",
    "food-drink": "food-drink",
    "travel-places": "travel-places",
    "activities": "activities",
    "objects": "objects",
    "symbols": "symbols",
}

SPANISH_TAGS = {
    "dog": "perro perrito mascota cachorro",
    "puppy": "cachorro perro perrito",
    "cat": "gato gatito mascota",
    "kitten": "gatito gato",
    "rabbit": "conejo conejito",
    "bunny": "conejo conejito",
    "bear": "oso osito",
    "panda": "panda oso",
    "lion": "leon",
    "tiger": "tigre",
    "fox": "zorro",
    "wolf": "lobo",
    "horse": "caballo pony",
    "unicorn": "unicornio magia",
    "cow": "vaca",
    "pig": "cerdito cochino puerquito",
    "sheep": "oveja borrego",
    "mouse": "raton",
    "hamster": "hamster",
    "frog": "rana sapo",
    "monkey": "mono chango",
    "chicken": "pollo gallina",
    "bird": "pajaro ave",
    "duck": "pato",
    "penguin": "pinguino",
    "owl": "buho",
    "eagle": "aguila",
    "butterfly": "mariposa",
    "bee": "abeja miel",
    "lady beetle": "catarina mariquita",
    "turtle": "tortuga",
    "fish": "pez pescado",
    "dolphin": "delfin",
    "whale": "ballena",
    "shark": "tiburon",
    "octopus": "pulpo",
    "crab": "cangrejo",
    "snail": "caracol",
    "dinosaur": "dinosaurio dino",
    "t-rex": "dinosaurio trex",
    "dragon": "dragon",
    "flower": "flor",
    "blossom": "flor",
    "rose": "rosa flor",
    "sunflower": "girasol flor",
    "tulip": "tulipan flor",
    "tree": "arbol",
    "palm": "palmera",
    "cactus": "cactus",
    "leaf": "hoja",
    "mushroom": "hongo",
    "star": "estrella",
    "moon": "luna",
    "sun": "sol",
    "cloud": "nube",
    "rainbow": "arcoiris",
    "rain": "lluvia",
    "snow": "nieve copo",
    "heart": "corazon amor",
    "sparkle": "brillo destello",
    "sparkles": "brillos magia",
    "fire": "fuego llama",
    "crown": "corona princesa rey",
    "magic": "magia varita",
    "party": "fiesta globo",
    "balloon": "globo fiesta",
    "gift": "regalo",
    "cake": "pastel cumple",
    "cupcake": "cupcake pastelito",
    "cookie": "galleta",
    "donut": "dona",
    "doughnut": "dona",
    "candy": "dulce caramelo",
    "lollipop": "paleta dulce",
    "chocolate": "chocolate",
    "ice cream": "helado nieve",
    "pizza": "pizza",
    "burger": "hamburguesa",
    "taco": "taco",
    "fries": "papas",
    "apple": "manzana fruta",
    "strawberry": "fresa fruta",
    "cherry": "cereza fruta",
    "banana": "platano fruta",
    "watermelon": "sandia fruta",
    "grape": "uva fruta",
    "orange": "naranja fruta",
    "lemon": "limon fruta",
    "peach": "durazno fruta",
    "pineapple": "pina fruta",
    "avocado": "aguacate",
    "milk": "leche",
    "juice": "jugo",
    "coffee": "cafe",
    "tea": "te",
    "water": "agua",
    "soccer": "futbol balon pelota",
    "football": "futbol balon",
    "basketball": "basquet pelota",
    "tennis": "tenis pelota",
    "baseball": "beisbol pelota",
    "volleyball": "voleibol pelota",
    "medal": "medalla premio",
    "trophy": "trofeo copa",
    "guitar": "guitarra musica",
    "piano": "piano teclado musica",
    "music": "musica nota cancion",
    "microphone": "microfono cantar",
    "book": "libro leer",
    "pencil": "lapiz dibujar",
    "crayon": "crayola pintar",
    "paint": "pintura arte",
    "scissors": "tijeras",
    "backpack": "mochila escuela",
    "glasses": "lentes gafas",
    "sunglasses": "lentes sol gafas",
    "ribbon": "mono liston",
    "bow": "mono liston",
    "dress": "vestido ropa",
    "shirt": "playera camisa",
    "shoe": "zapato tenis",
    "hat": "sombrero gorra",
    "house": "casa hogar",
    "home": "casa hogar",
    "school": "escuela",
    "castle": "castillo princesa",
    "car": "carro auto coche",
    "bus": "camion autobus",
    "bicycle": "bicicleta bici",
    "airplane": "avion viaje",
    "rocket": "cohete espacio",
    "boat": "barco",
    "train": "tren",
    "smile": "feliz sonrisa risa",
    "grin": "feliz risa",
    "laugh": "risa carcajada",
    "happy": "feliz alegre",
    "wink": "guino",
    "sleep": "dormir sueno",
    "cry": "llorar triste",
    "love": "amor corazon",
    "cool": "lentes genial",
    "angel": "angel",
    "hug": "abrazo",
    "girl": "nina chica",
    "boy": "nino chico",
    "family": "familia",
    "hand": "mano",
    "wave": "hola saludo mano",
    "clap": "aplauso",
    "thumb": "pulgar bien",
    "dance": "bailar danza",
    "swim": "nadar",
    "run": "correr",
    "camera": "camara foto",
    "clock": "reloj hora",
    "lamp": "lampara",
    "umbrella": "paraguas sombrilla",
    "diamond": "diamante gema",
    "gem": "gema joya",
    "ghost": "fantasma",
    "robot": "robot",
    "alien": "alien",
    "fairy": "hada magia",
    "mermaid": "sirena mar",
    "princess": "princesa corona",
    "prince": "principe",
    "astronaut": "astronauta espacio",
    "planet": "planeta espacio",
    "butterfly": "mariposa",
}

SKIN_TONES = {"1F3FB", "1F3FC", "1F3FD", "1F3FE", "1F3FF"}


def acquire_openmoji(work_dir: str) -> str:
    repo_dir = os.path.join(work_dir, "openmoji")
    print("Intentando sparse git clone de OpenMoji...")
    cmd = [
        "git", "clone", "--depth", "1", "--filter=blob:none", "--sparse",
        REPO_URL, repo_dir,
    ]
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode == 0:
        res2 = subprocess.run(
            ["git", "-C", repo_dir, "sparse-checkout", "set", "data", "black/svg"],
            capture_output=True, text=True,
        )
        if res2.returncode == 0 and os.path.isfile(os.path.join(repo_dir, "data", "openmoji.json")):
            print("OpenMoji descargado via sparse clone.")
            return repo_dir
        print("sparse-checkout fallo:", res2.stderr.strip())
    else:
        print("git clone fallo:", res.stderr.strip())

    for url in TAR_URLS:
        print(f"Intentando descarga tarball: {url}")
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "StickersPD01-Builder"})
            with urllib.request.urlopen(req, timeout=90) as resp:
                data = resp.read()
            os.makedirs(repo_dir, exist_ok=True)
            with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tf:
                for m in tf.getmembers():
                    parts = m.name.split("/", 1)
                    if len(parts) != 2:
                        continue
                    rel = parts[1]
                    if rel == "data/openmoji.json" or (rel.startswith("black/svg/") and rel.endswith(".svg")):
                        target = os.path.join(repo_dir, rel)
                        os.makedirs(os.path.dirname(target), exist_ok=True)
                        src = tf.extractfile(m)
                        if src is not None:
                            with open(target, "wb") as out:
                                out.write(src.read())
            if os.path.isfile(os.path.join(repo_dir, "data", "openmoji.json")):
                print("OpenMoji descargado via tarball.")
                return repo_dir
        except Exception as exc:
            print(f"Tarball fallo ({url}): {exc}")

    raise RuntimeError("No se pudo descargar OpenMoji desde GitHub.")


def minify_svg(raw: str) -> str:
    s = re.sub(r"<\?xml[^>]*\?>", "", raw, flags=re.IGNORECASE)
    s = re.sub(r"<!--.*?-->", "", s, flags=re.DOTALL)
    s = re.sub(r"<g[^>]*id=[\"']grid[\"'][^>]*>.*?</g>", "", s, flags=re.DOTALL | re.IGNORECASE)
    s = re.sub(r"\s+", " ", s)
    s = s.replace("> <", "><").strip()
    return s


def is_skin_tone_variant(entry: dict) -> bool:
    if str(entry.get("skintone") or "").strip():
        return True
    if str(entry.get("skintone_combination") or "").strip():
        return True
    hx = str(entry.get("hexcode") or "").upper()
    return any(p in SKIN_TONES for p in hx.split("-"))


def build_spanish_tags(text_lower: str) -> str:
    extra = []
    for en_key, es_val in SPANISH_TAGS.items():
        if " " in en_key:
            if en_key in text_lower:
                extra.append(es_val)
        else:
            if re.search(r"\b" + re.escape(en_key) + r"\b", text_lower):
                extra.append(es_val)
    return " ".join(dict.fromkeys(" ".join(extra).split()))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source-dir", default="", help="Directorio local de OpenMoji (opcional)")
    parser.add_argument("--exclusions", default="scripts/openmoji_exclusions.json")
    parser.add_argument("--out-dir", default="app/src/main/assets/openmoji")
    args = parser.parse_args()

    with open(args.exclusions, "r", encoding="utf-8") as f:
        cfg = json.load(f)

    allowed_groups = {GROUP_ALIASES.get(g.strip().lower(), g.strip().lower()) for g in cfg.get("allowed_groups", [])}
    excluded_subgroups = {sg.strip().lower() for sg in cfg.get("excluded_subgroups", [])}
    excluded_hex = {h.strip().upper() for h in cfg.get("excluded_hexcodes", [])}
    excluded_subs = [k.strip().lower() for k in cfg.get("excluded_keywords_substring", []) if k.strip()]
    excluded_words = [k.strip().lower() for k in cfg.get("excluded_keywords_word", []) if k.strip()]
    word_patterns = [re.compile(r"\b" + re.escape(w) + r"\b", re.IGNORECASE) for w in excluded_words]

    tmp_dir = None
    try:
        if args.source_dir:
            repo_dir = args.source_dir
        else:
            tmp_dir = tempfile.mkdtemp(prefix="openmoji_")
            repo_dir = acquire_openmoji(tmp_dir)

        meta_path = os.path.join(repo_dir, "data", "openmoji.json")
        svg_src_dir = os.path.join(repo_dir, "black", "svg")
        with open(meta_path, "r", encoding="utf-8") as f:
            entries = json.load(f)

        out_svg_dir = os.path.join(args.out_dir, "svg")
        if os.path.exists(args.out_dir):
            shutil.rmtree(args.out_dir)
        os.makedirs(out_svg_dir, exist_ok=True)

        kept_items = []
        seen_hex = set()
        stats_kept = Counter()
        stats_skip = Counter()

        for entry in entries:
            raw_group = str(entry.get("group") or "").strip().lower()
            group = GROUP_ALIASES.get(raw_group, raw_group)
            if group not in allowed_groups:
                continue

            if is_skin_tone_variant(entry):
                stats_skip["skin_tone"] += 1
                continue

            subgroup = str(entry.get("subgroups") or entry.get("subgroup") or "").strip().lower()
            if subgroup in excluded_subgroups:
                stats_skip[f"subgroup:{subgroup}"] += 1
                continue

            hexcode = str(entry.get("hexcode") or "").strip().upper()
            if not hexcode or hexcode in seen_hex:
                continue
            hex_parts = set(hexcode.split("-"))
            base_hex = hexcode.split("-")[0]
            if hexcode in excluded_hex or base_hex in excluded_hex or (hex_parts & excluded_hex):
                stats_skip["hexcode"] += 1
                continue

            annotation = str(entry.get("annotation") or "").strip()
            tags = str(entry.get("tags") or "").strip()
            om_tags = str(entry.get("openmoji_tags") or "").strip()
            combined = f"{annotation} {tags} {om_tags}".lower()

            blocked = False
            for sub in excluded_subs:
                if sub in combined:
                    blocked = True
                    stats_skip["keyword_sub"] += 1
                    break
            if not blocked:
                for pat in word_patterns:
                    if pat.search(combined):
                        blocked = True
                        stats_skip["keyword_word"] += 1
                        break
            if blocked:
                continue

            src_file = os.path.join(svg_src_dir, f"{hexcode}.svg")
            if not os.path.isfile(src_file):
                stats_skip["missing_svg"] += 1
                continue

            with open(src_file, "r", encoding="utf-8", errors="ignore") as sf:
                raw_svg = sf.read()
            mini = minify_svg(raw_svg)
            if "<svg" not in mini.lower() or "</svg>" not in mini.lower():
                stats_skip["invalid_svg"] += 1
                continue

            out_name = f"{hexcode}.svg"
            with open(os.path.join(out_svg_dir, out_name), "w", encoding="utf-8") as df:
                df.write(mini)

            seen_hex.add(hexcode)
            es_tags = build_spanish_tags(combined)
            all_tags = " ".join(x for x in [tags, om_tags, es_tags, subgroup.replace("-", " ")] if x).strip()
            title = annotation[:1].upper() + annotation[1:] if annotation else hexcode

            kept_items.append({
                "id": f"om:{hexcode}",
                "group": group,
                "subgroup": subgroup,
                "title": title,
                "file": f"svg/{out_name}",
                "hex": hexcode,
                "tags": all_tags,
                "starter": False,
            })
            stats_kept[group] += 1

        index_path = os.path.join(args.out_dir, "index.json")
        with open(index_path, "w", encoding="utf-8") as f:
            json.dump({"groups": sorted(allowed_groups), "items": kept_items}, f, ensure_ascii=False)

        print("=== Resumen OpenMoji ===")
        for g in sorted(allowed_groups):
            print(f"  {g:20s}: {stats_kept[g]:4d} dibujos incluidos")
        print(f"  TOTAL incluidos     : {len(kept_items)}")
        print("  Descartados por filtro:", dict(stats_skip))
        if len(kept_items) == 0:
            raise RuntimeError("0 dibujos incluidos: revisa scripts/openmoji_exclusions.json.")
    finally:
        if tmp_dir and os.path.exists(tmp_dir):
            shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
