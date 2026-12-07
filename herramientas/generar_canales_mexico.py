#!/usr/bin/env python3
"""
Genera app/src/main/assets/canales_mexico.m3u: todos los canales mexicanos que
publican los repos públicos iptv-org/iptv y Free-TV/IPTV, sin tocar canales.m3u.

Uso (desde la raíz del repo, con los repos clonados aparte):
  python herramientas/generar_canales_mexico.py \
      --iptv RUTA/iptv-org-iptv --db RUTA/iptv-org-database --freetv RUTA/Free-TV-IPTV \\
      --freetv-m3u RUTA/playlist_mexico.m3u8 --pablopom RUTA/TELEVISION9

Reglas:
- Los canales que ya están en canales.m3u se saltan (esa lista no se mueve).
- Las tarjetas "solo antena" de canales.m3u (Nu9ve, Azteca 7) sí se agregan,
  pero con el nombre "<canal> (internet)" para no confundirse con la de antena.
- Varias direcciones del mismo canal se juntan: la mejor queda como principal y
  las demás como #BC-TRY (respaldo automático).
- Se omiten los canales de TV de paga (lista PAGA) y los que solo existen como
  IP suelta, que casi siempre son retransmisiones de cableras.
- Excepción: tele abierta que solo existe como IP suelta (ABIERTOS_POR_IP) se
  agrega en el grupo "Comunitarios", para que nunca parezca oficial.
"""
import argparse
import csv
import ipaddress
import re
import unicodedata
from collections import OrderedDict
from pathlib import Path
from urllib.parse import urlparse

CATEGORIAS = {
    "general": "General", "news": "Noticias", "sports": "Deportes",
    "entertainment": "Entretenimiento", "religious": "Religiosos", "music": "Música",
    "movies": "Películas", "kids": "Infantiles", "animation": "Infantiles",
    "series": "Series", "education": "Educativo", "legislative": "Noticias",
    "culture": "Cultura", "documentary": "Documentales", "lifestyle": "Estilo de vida",
    "shop": "Compras", "comedy": "Comedia", "business": "Negocios", "travel": "Viajes",
    "classic": "Clásicos", "outdoor": "Aire libre", "family": "Familia",
    "cooking": "Cocina", "science": "Ciencia", "auto": "Autos", "public": "Cultura",
    "relax": "Relax", "weather": "Clima",
}

# Canales de TV de paga (cable/satélite). En los repos aparecen como retransmisiones
# de cableras de otros países; no son señal abierta, así que no se agregan.
PAGA = re.compile(
    r"^(tudn|bandamax|telehit|de pelicula|distrito comedia|discovery|fox( |$)|golden|"
    r"univision latin america|tlnovelas|az (corazon|cinema|mundo)|cinelatino|claro cinema|"
    r"national geographic|sky sports|multipremier|bitme|mc$|aym sports|unicable|"
    r"las estrellas latinoamerica|canal 5 latinoamerica)",
    re.IGNORECASE,
)

# Canales de señal abierta que en los repos solo existen como IP suelta. Se aceptan
# (en el grupo "Comunitarios") porque son tele abierta; todo lo demás con IP suelta se omite.
ABIERTOS_POR_IP = {"azteca 7 (internet)", "nu9ve (internet)", "canal 5 (mexico)"}

# Archivo de iptv-org -> grupo fijo (plataformas gratuitas con anuncios).
GRUPO_POR_ARCHIVO = {
    "mx_pluto.m3u": "Pluto TV",
    "mx_samsung.m3u": "Samsung TV Plus",
    "mx_amagi.m3u": "Estrella Media",
}


def normalizar(t: str) -> str:
    t = unicodedata.normalize("NFD", t)
    t = "".join(c for c in t if unicodedata.category(c) != "Mn")
    return re.sub(r"\s+", " ", t.lower()).strip()


def limpiar_nombre(nombre: str) -> str:
    nombre = nombre.replace("Ⓢ", "")                                # marca editorial de algunas listas
    nombre = re.sub(r"\[[^\]]*\]", "", nombre)                  # [Not 24/7], [Geo-blocked]
    nombre = re.sub(r"\(\s*\d{3,4}p\s*\)", "", nombre)           # (720p)
    nombre = re.sub(r"\s+Pluto TV$", "", nombre.strip())          # "Acapulco Shore Pluto TV"
    return re.sub(r"\s+", " ", nombre).strip()


def es_ip(url: str) -> bool:
    host = urlparse(url).hostname or ""
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


def calidad(url: str, extinf: str) -> tuple:
    """Menor = mejor: dominio antes que IP, https antes que http, 24/7 antes que parcial."""
    return (
        es_ip(url),
        not url.startswith("https"),
        "Not 24/7" in extinf,
        "Geo-blocked" in extinf,
    )


def leer_m3u(ruta: Path):
    extinf = None
    for linea in ruta.read_text(encoding="utf-8").splitlines():
        linea = linea.strip()
        if linea.startswith("#EXTINF"):
            extinf = linea
        elif linea and not linea.startswith("#") and extinf:
            tvg = re.search(r'tvg-id="([^"]*)"', extinf)
            nombre = extinf.split(",", 1)[1] if "," in extinf else "Canal"
            yield (tvg.group(1) if tvg else ""), nombre, linea, extinf
            extinf = None


def leer_freetv(ruta: Path):
    fila = re.compile(r"\|\s*\d+\s*\|\s*([^|]+?)\s*\|\[>\]\(([^)]+)\)\s*\|\s*(?:<img[^>]*src=\"([^\"]+)\")?[^|]*\|\s*([^|]*?)\s*\|")
    for linea in ruta.read_text(encoding="utf-8").splitlines():
        m = fila.search(linea)
        if not m:
            continue
        nombre, url, logo, epg = m.groups()
        if epg.strip().endswith(".es"):   # Alcarria TV es de España; está mal listado
            continue
        yield nombre.replace("Ⓢ", "").strip(), url.strip(), logo or "", epg.strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--iptv", required=True, type=Path)
    ap.add_argument("--db", required=True, type=Path)
    ap.add_argument("--freetv", type=Path)
    ap.add_argument("--freetv-m3u", type=Path, help="playlist_mexico.m3u8 de Free-TV/IPTV")
    ap.add_argument("--pablopom", type=Path, help="TELEVISION9; solo se importan feeds MDStream de Multimedios incluidos en la lista permitida")
    ap.add_argument("--repo", type=Path, default=Path(__file__).resolve().parent.parent)
    args = ap.parse_args()

    assets = args.repo / "app/src/main/assets"
    existentes, solo_antena, urls_existentes = set(), set(), set()
    nombre = None
    for linea in (assets / "canales.m3u").read_text(encoding="utf-8").splitlines():
        if linea.startswith("#BC-TRY:"):
            urls_existentes.add(linea[8:].strip())
        elif linea.startswith("http"):
            urls_existentes.add(linea.strip())
        if linea.startswith("#EXTINF"):
            nombre = normalizar(linea.split(",", 1)[1])
            existentes.add(nombre)
        elif linea.startswith("antena:") and nombre:
            solo_antena.add(nombre)

    # Base de datos de iptv-org: categorías, logos, canales cerrados o para adultos.
    info = {}
    with open(args.db / "data/channels.csv", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            info[r["id"]] = r
    logos = {}
    with open(args.db / "data/logos.csv", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r["channel"] not in logos or (r["in_use"] == "TRUE" and r["format"] in ("PNG", "JPEG")):
                logos.setdefault(r["channel"], r["url"])
                if r["in_use"] == "TRUE" and r["format"] == "PNG":
                    logos[r["channel"]] = r["url"]

    canales = OrderedDict()  # clave normalizada -> datos

    def agregar(tvg_id, nombre_crudo, url, extinf, grupo_fijo=None, logo=""):
        cid = tvg_id.split("@")[0]
        datos = info.get(cid, {})
        if datos.get("is_nsfw") == "TRUE" or datos.get("closed"):
            return
        if url in urls_existentes:   # misma señal que ya está en canales.m3u con otro nombre
            return
        nombre_limpio = limpiar_nombre(nombre_crudo)
        if PAGA.search(normalizar(nombre_limpio)):
            return
        clave = normalizar(nombre_limpio)
        if clave in existentes and clave not in solo_antena:
            return
        if clave in solo_antena:
            nombre_limpio += " (internet)"
            clave = normalizar(nombre_limpio)
        c = canales.setdefault(clave, {
            "nombre": nombre_limpio, "urls": [], "logo": "", "grupo_fijo": grupo_fijo,
            "categoria": "",
        })
        if url not in [u for u, _ in c["urls"]]:
            c["urls"].append((url, extinf))
        c["logo"] = c["logo"] or logos.get(cid, "") or logo
        if not c["categoria"] and datos.get("categories"):
            c["categoria"] = datos["categories"].split(";")[0]
        c["grupo_fijo"] = c["grupo_fijo"] or grupo_fijo

    for archivo in sorted((args.iptv / "streams").glob("mx*.m3u")):
        for tvg_id, nombre_crudo, url, extinf in leer_m3u(archivo):
            agregar(tvg_id, nombre_crudo, url, extinf, GRUPO_POR_ARCHIVO.get(archivo.name))

    if args.freetv and (args.freetv / "lists/mexico.md").exists():
        for nombre_crudo, url, logo, epg in leer_freetv(args.freetv / "lists/mexico.md"):
            agregar(epg if "." in epg else "", nombre_crudo, url, "", None, logo)

    # Segunda lista de Free-TV: solo entradas declaradas como mexicanas y del grupo Mexico.
    # Evita importar por accidente el resto de canales internacionales del archivo.
    if args.freetv_m3u and args.freetv_m3u.exists():
        for tvg_id, nombre_crudo, url, extinf in leer_m3u(args.freetv_m3u):
            if 'tvg-country="MX"' not in extinf or 'group-title="Mexico"' not in extinf:
                continue
            if tvg_id.lower().endswith(".es"):
                continue
            agregar(tvg_id, nombre_crudo, url, extinf)
            logo_lista = re.search(r'tvg-logo="([^"]+)"', extinf)
            clave = normalizar(limpiar_nombre(nombre_crudo))
            if logo_lista and clave in canales:
                canales[clave]["logo"] = logo_lista.group(1)

    # PABLOPOM/TELEVISION9 mezcla señales abiertas con feeds de paga/no verificables.
    # Importamos exclusivamente los cinco feeds MDStream de Multimedios identificados
    # por nombre y dominio; nunca se procesa el resto de sus 288 entradas.
    if args.pablopom and args.pablopom.exists():
        permitidos = {
            "multimedios cdmx": "Multimedios CDMX",
            "multimedios mty": "Multimedios Monterrey",
            "multimedios laguna": "Multimedios Laguna",
            "multimedios gdl": "Multimedios Guadalajara",
            "multimedios puebla": "Multimedios Puebla",
        }
        extinf_actual = None
        for linea in args.pablopom.read_text(encoding="utf-8").splitlines():
            linea = linea.strip()
            if linea.startswith("#EXTINF"):
                extinf_actual = linea
            elif linea.startswith("http") and extinf_actual:
                nombre_crudo = extinf_actual.split(",", 1)[-1].strip()
                clave_nombre = normalizar(nombre_crudo.split(":")[-1])
                host = (urlparse(linea).hostname or "").lower()
                nombre_final = permitidos.get(clave_nombre)
                if nombre_final and host == "mdstrm.com":
                    agregar("", nombre_final, linea, extinf_actual, "Regionales")
                extinf_actual = None

    def grupo_de(c, principal):
        if c["grupo_fijo"]:
            return c["grupo_fijo"]
        if es_ip(principal):
            return "Comunitarios"
        return CATEGORIAS.get(c["categoria"], "Regionales")

    orden_grupos = ["Noticias", "General", "Entretenimiento", "Deportes", "Cultura", "Educativo",
                    "Infantiles", "Películas", "Series", "Música", "Religiosos"]
    salida = []
    for c in canales.values():
        urls = sorted(c["urls"], key=lambda ue: calidad(*ue))
        principal = urls[0][0]
        if es_ip(principal) and not c["grupo_fijo"] and normalizar(c["nombre"]) not in ABIERTOS_POR_IP:
            continue  # retransmisión de cablera de un canal que no es tele abierta
        salida.append((grupo_de(c, principal), c, [u for u, _ in urls]))

    def llave_orden(item):
        g = item[0]
        especiales = ["Comunitarios", "Estrella Media", "Samsung TV Plus", "Pluto TV"]
        if g in especiales:
            pos = 100 + especiales.index(g)
        elif g in orden_grupos:
            pos = orden_grupos.index(g)
        else:
            pos = 50
        return (pos, g, normalizar(item[1]["nombre"]))

    salida.sort(key=llave_orden)

    lineas = [
        "#EXTM3U",
        "# Canales de México sacados de repos públicos de GitHub:",
        "#   https://github.com/iptv-org/iptv (streams/mx*.m3u)",
        "#   https://github.com/Free-TV/IPTV (lists/mexico.md)",
        "# NO edites a mano: se regenera con herramientas/generar_canales_mexico.py",
        "# (la acción 'Actualizar canales de México' lo hace sola cada semana).",
        "# Los canales de canales.m3u no se repiten aquí.",
        "# No incluye canales de TV de paga. Grupo 'Comunitarios' = tele abierta que solo",
        "# existe como retransmisión de terceros (no de la televisora); puede fallar sin aviso.",
        "",
    ]
    grupo_actual = None
    for grupo, c, urls in salida:
        if grupo != grupo_actual:
            lineas += ["", f"# ---------- {grupo} ----------"]
            grupo_actual = grupo
        logo = f' tvg-logo="{c["logo"]}"' if c["logo"] else ""
        lineas.append(f'#EXTINF:-1{logo} group-title="{grupo}",{c["nombre"]}')
        lineas += [f"#BC-TRY:{u}" for u in urls[1:]]
        lineas.append(urls[0])

    destino = assets / "canales_mexico.m3u"
    destino.write_text("\n".join(lineas) + "\n", encoding="utf-8")

    from collections import Counter
    cuenta = Counter(g for g, _, _ in salida)
    print(f"{len(salida)} canales nuevos -> {destino}")
    for g, n in sorted(cuenta.items(), key=lambda x: -x[1]):
        print(f"  {n:4d}  {g}")


if __name__ == "__main__":
    main()
