# BienChipocludo (Fire TV)

App para ver la tele abierta gratis en Fire TV / Android TV, con una interfaz bien cute:

- **Catálogo con tarjetas y logos** de todos los canales, con **vista previa en vivo** del canal que tengas seleccionado.
- **Buscador** por nombre, número (2.1, 11.1…) o grupo (Televisa, Cultura, Monterrey…).
- Catálogo de canales abiertos y gratuitos por internet; las fuentes disponibles se prueban y pueden tener respaldos.
- **+300 canales de México extra** sacados de repos públicos de GitHub (iptv-org y Free-TV): regionales, estatales, Multimedios, Pluto TV y más. Se actualizan solos cada semana.
- **HDHomeRun opcional**: puede sumar señales locales, pero no es necesario para usar los canales que tienen transmisión por internet.
- **🎨 Personalizar**: modo claro u oscuro y 6 tonos (Chicle, Uva, Menta, Mandarina, Cielo, Fresa).
- **Botón ⬇ Actualizar**: baja e instala la versión más nueva desde GitHub Releases.

## También para Nintendo Switch

En la carpeta [`switch/`](switch/) está la versión **homebrew para Nintendo Switch** (`.nro`, para Atmosphère), con
los mismos canales, favoritos, buscador, respaldos y tonos. Se descarga de las releases que dicen
*BienChipocludo para Switch*. Instrucciones en [`switch/README.md`](switch/README.md).

## 1. Compilar el APK (GitHub hace el trabajo)

1. Crea un repositorio nuevo en GitHub (por ejemplo `Nopal-Dev/BienChipocludo`).
2. Sube esta carpeta:
   ```powershell
   cd BienChipocludo
   git init
   git add .
   git commit -m "BienChipocludo"
   git branch -M main
   git remote add origin https://github.com/Nopal-Dev/BienChipocludo.git
   git push -u origin main
   ```
3. En la pestaña **Actions** se compila solo (tarda unos 4–6 minutos). Al terminar aparece en **Releases** el archivo `BienChipocludo.apk`.

Cada vez que hagas `git push`, se genera una versión nueva que se instala encima de la anterior.

## 2. Instalar en la Fire TV

1. En la Fire TV: **Configuración → Mi Fire TV → Opciones para desarrolladores** y activa **Instalar apps desconocidas** (o **Apps de origen desconocido**). Si no ves *Opciones para desarrolladores*, ve a **Mi Fire TV → Acerca de** y presiona 7 veces el nombre del dispositivo.
2. Instala la app **Downloader** (de AFTVnews) desde la tienda de Amazon.
3. En Downloader escribe esta dirección y dale a Go:
   `https://github.com/Nopal-Dev/BienChipocludo/releases/latest/download/BienChipocludo.apk`
   (Para no teclear tanto, puedes acortarla con un acortador de links.)
4. Instala. La app aparece en *Tus apps y canales* como **BienChipocludo**.

## 3. Uso con el control

**En el catálogo:** muévete con las flechas (la vista previa cambia sola), OK para ver en grande, ☰ para ajustes.

- **Favoritos ⭐:** con una tarjeta enfocada presiona **⏯ (play/pausa)** para agregarlos o quitarlos. Mantén OK para abrir la configuración del canal; ahí puedes subir o bajar su posición entre los favoritos. El orden se guarda.
- Las tarjetas se cargan por partes conforme bajas, y los canales de internet llegan en segundo plano sin trabar la pantalla.

**En pantalla completa:**

- Mantén presionado **OK / ENTER 0.8 segundos** para abrir la configuración del canal actual (en el catálogo, la del canal enfocado).
- Ahí puedes probar cada señal por separado, activarla/desactivarla y elegir la señal predeterminada.
- Una pulsación normal de OK conserva su función habitual.

| Botón | Qué hace |
|---|---|
| ▲ / ▼ | Cambiar de canal |
| OK, ◄ o ► | Mostrar qué canal estás viendo |
| ☰ (menú) | Ajustes |
| Atrás | Regresar al catálogo |

Abre la app en el último canal que viste.

Para que el botón **Actualizar** pueda instalar, la primera vez dale permiso: Configuración → Mi Fire TV → Opciones para desarrolladores → Instalar apps desconocidas → BienChipocludo.

## 4. Señales gratuitas por internet

BienChipocludo reproduce direcciones de streaming compatibles (HLS/M3U) sin exigir una antena ni una suscripción. Algunas televisoras limitan ciertos programas o eventos por derechos de transmisión, por lo que una señal puede estar disponible solo en su sitio o aplicación oficial.

- El HDHomeRun es opcional y solo agrega canales locales que ya recibe el sintonizador.
- Si un canal no tiene una URL gratuita compatible, seguirá visible para que puedas revisar su configuración, pero la app avisará que todavía no hay una señal en línea; no inventa una dirección ni intenta reproducir el marcador interno `antena:`.
- Las señales comunitarias pueden cambiar o dejar de funcionar. En el panel puedes probar cada URL, apagar las que fallen y elegir la predeterminada.

## 5. Agregar o arreglar canales de internet

- **Rápido:** en ☰ Ajustes pon la dirección de una lista M3U tuya (por ejemplo un archivo `.m3u` en tu repositorio, usando su enlace "Raw"). Esos canales se agregan a los incluidos.
- **Permanente:** edita `app/src/main/assets/canales.m3u` y haz `git push`.

Las televisoras a veces cambian sus direcciones. Si un canal deja de funcionar, busca la dirección nueva en
[iptv-org/streams/mx.m3u](https://github.com/iptv-org/iptv/blob/master/streams/mx.m3u). Usa de preferencia las que vienen de los servidores de la propia televisora y no las que son una IP suelta (esas suelen ser retransmisiones no autorizadas).

Canal 22 e Ingenio TV solo se ven desde México.

## 5. Canales de México de repos públicos

Además de `canales.m3u` (que no se toca), la app carga `app/src/main/assets/canales_mexico.m3u`,
con canales mexicanos de [iptv-org/iptv](https://github.com/iptv-org/iptv), las dos listas de
[Free-TV/IPTV](https://github.com/Free-TV/IPTV) y una selección limitada de señales Multimedios
de [PABLOPOM/m3u](https://github.com/PABLOPOM/m3u), agrupados por tipo (Noticias, Regionales, Pluto TV…).

- La acción **Actualizar canales de México** lo regenera cada lunes; también puedes correrla a mano en *Actions → Run workflow*.
- La app baja la versión más nueva directo de GitHub, así que no hace falta reinstalar. Si no hay internet, usa la que viene en el APK.
- No se repiten los canales que ya están en `canales.m3u`, y no se agregan canales de TV de paga.
- De PABLOPOM solo se aceptan cinco señales MDStream identificadas como Multimedios (CDMX, Monterrey, Laguna, Guadalajara y Puebla); se ignoran las demás entradas porque esa lista también mezcla señales de paga y retransmisiones no verificadas.
- El grupo **Comunitarios** es tele abierta que solo existe como retransmisión de terceros; puede fallar sin aviso.
- Para regenerarlo en tu compu: `python herramientas/generar_canales_mexico.py --iptv … --db … --freetv …` (ver instrucciones dentro del script).

## YouTube ▶

El botón **▶** de arriba abre la sección de YouTube, dentro de la misma app:

- **⭐ Mis canales (sin clave):** lo más nuevo de los canales que sigues, usando los feeds públicos de YouTube. Trae varios canales mexicanos de fábrica. Presiona **⭐** otra vez (o ☰) para agregar un canal por su @usuario o quitar canales; mientras ves un video, **☰** sigue o deja de seguir su canal.
- **🔥 Tendencias** de México y **🔎 búsqueda** (necesitan clave, ver abajo) y **🕘 historial** de lo último que viste.
- Reproductor oficial de YouTube a pantalla completa: **OK/⏯** pausa, **◄ ►** 10 s, **⏪ ⏩** 30 s, **▲ ▼** siguiente/anterior video, **Atrás** sale. Al terminar un video sigue el próximo de la lista.
- Algunos videos (sobre todo música con derechos) no se dejan ver fuera de YouTube; en ese caso la app ofrece abrirlo en la app oficial de YouTube.

**Clave (opcional, gratis):** solo para el buscador y las tendencias se necesita una clave de *YouTube Data API v3*. Sin clave, esos dos botones se esconden y todo lo demás funciona.
1. En [console.cloud.google.com](https://console.cloud.google.com) crea un proyecto y activa **YouTube Data API v3**.
2. En **Credenciales → Crear credenciales → Clave de API**, cópiala.
3. Guárdala en GitHub como secreto **`YOUTUBE_API_KEY`** (Settings → Secrets and variables → Actions) para que venga dentro del APK, o pégala en la app con **🔑**.

**Iniciar sesión (👤, opcional):** con tu cuenta, ⭐ muestra lo nuevo de **tus suscripciones** de YouTube, tienes **👍 Videos que te gustaron**, y el buscador y 🔥 funcionan aunque no haya clave. Se inicia sesión al estilo tele: la app muestra un código y lo escribes en **google.com/device** desde tu celular. La app solo pide permiso de *ver* tu cuenta (no puede publicar ni borrar nada).

Para activarlo (una sola vez, en el mismo proyecto de Google Cloud de la clave):
1. [Google Auth Platform → Público](https://console.cloud.google.com/auth/audience): tipo de usuario **Externo**, y dale **Publicar app** (si la dejas "En prueba", la sesión caduca cada 7 días). Al iniciar sesión Google avisará que la app no está verificada: es normal para apps personales; elige *Configuración avanzada → Ir a…*.
2. [Clientes → Crear cliente](https://console.cloud.google.com/auth/clients/create): tipo **TV y dispositivos de entrada limitada**. Copia el **ID de cliente** y el **Secreto del cliente**.
3. En GitHub guarda los secretos **`YOUTUBE_OAUTH_CLIENT_ID`** y **`YOUTUBE_OAUTH_CLIENT_SECRET`** y vuelve a compilar.

La cuota gratis es de 10,000 unidades al día: una búsqueda gasta ~100 y una página de tendencias ~1 (unas 100 búsquedas diarias).

## Estructura

```
app/src/main/java/mx/nopal/bienchipocludo/
  MainActivity.kt       Pantalla, reproductor (Media3/ExoPlayer) y control remoto
  Fuentes.kt            HDHomeRun (descubrimiento + lineup.json) y lector de listas M3U
  AdaptadorCanales.kt   Tarjetas del catálogo
  Actualizador.kt       Busca, descarga e instala versiones nuevas de GitHub
app/src/main/assets/canales.m3u   Canales de internet incluidos
.github/workflows/compilar.yml    Compila y publica el APK
```

## Llave de firma

El APK se firma en GitHub Actions con una llave privada guardada en los secretos del repo
(`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_PASSWORD`, alias `bienchipocludo`).
La llave **no** está en el repo. Guarda tu respaldo (`bienchipocludo-release.jks`) en un lugar seguro:
si se pierde, las nuevas versiones ya no se podrán instalar encima de las viejas.
