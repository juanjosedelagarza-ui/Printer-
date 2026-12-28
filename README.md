# Stickers PD01 (v2)

Actualización con carpetas, catálogo OpenMoji filtrado, lienzo por capas, edición iterativa con Gemini Helium (`minimal`) y control parental por PIN.

## Cómo compilar el APK en GitHub
1. Sube el contenido de este ZIP a tu repositorio en GitHub (reemplazando los archivos anteriores en la rama `main`).
2. GitHub Actions ejecuta `.github/workflows/build-apk.yml`, que:
   - Corre `python3 scripts/fetch_openmoji.py` para descargar los SVG negros de las 8 carpetas elegidas desde OpenMoji y filtrar automáticamente contenido sexual, insultos (ej. dedo medio), alcohol, tabaco, armas, muerte/terror y variantes de tono de piel repetidas.
   - Compila el APK e incluye todos los dibujos **dentro** de la app (ya instalada no vuelve a conectarse a OpenMoji).
3. Descarga el artifact `Stickers-PD01-APK` e instálalo en la tablet.

## Configuración inicial en la tablet (solo una vez)
1. Abre la app y toca **⚙ Papás** (o mantén presionado el título **Stickers PD01**).
2. PIN inicial: **`1234`** (cámbialo ahí mismo).
3. Pega tu **API key de Gemini** (se guarda únicamente en la tablet; **nunca** la subas a GitHub).
4. Revisa el modelo (`gemini-helium`), thinking (`MINIMAL`) y el tope diario de **varitas mágicas** (por defecto `20`).

## Cómo ajustar los dibujos bloqueados de OpenMoji
Edita `scripts/openmoji_exclusions.json` en GitHub y vuelve a correr el workflow.
Nota: berenjena (`1F346`) y durazno (`1F351`) se dejaron como alimentos; si prefieres quitarlos, agrégalos a `excluded_hexcodes`.

## Notas de seguridad
- Sin botón de generación de imágenes rasterizadas (solo SVG vectoriales limpios para térmica).
- 3 capas de filtro en IA: lista local ES/EN antes de gastar tokens, instrucciones fijas infantiles + `safetySettings` en `BLOCK_LOW_AND_ABOVE`, y sanitizador estricto de SVG antes de pintar o guardar.
