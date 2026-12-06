# BienChipocludo (Fire TV)

App para ver la tele abierta gratis en Fire TV / Android TV. Junta en una sola lista:

- **Canales de antena**, por medio de un sintonizador de red **HDHomeRun** (lo encuentra solo en tu red).
- **Canales por internet** que las televisoras transmiten gratis: Canal Once, Canal 22, Ingenio TV, Canal del Congreso, Capital 21, ADN 40, Imagen TV (están en `app/src/main/assets/canales.m3u`).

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

| Botón | Qué hace |
|---|---|
| ▲ / ▼ | Cambiar de canal |
| OK o ◄ | Abrir la lista de canales |
| ► | Mostrar qué canal estás viendo |
| ☰ (menú) | Ajustes |
| Atrás | Cerrar la lista / salir |

Abre la app en el último canal que viste.

## 4. Antena (HDHomeRun)

La Fire TV no puede usar una antena directamente, así que necesitas un **HDHomeRun** (SiliconDust) conectado al módem por cable de red, con la antena conectada a él. Para México sirve cualquier modelo ATSC (por ejemplo HDHomeRun FLEX DUO o CONNECT DUO).

1. Conecta antena y HDHomeRun, y haz el escaneo de canales una vez con la app oficial de HDHomeRun o entrando a `http://my.hdhomerun.com` desde la compu.
2. Abre BienChipocludo: los canales de antena aparecen primero con su número (2.1, 5.1, 7.1…).
3. Si no los encuentra solo, pon la IP del HDHomeRun en **☰ Ajustes** (la ves en la página del router o en la app de HDHomeRun).

**Ojo con MPEG-2:** algunos canales en México transmiten video MPEG-2 y no todas las Fire TV lo decodifican. Si un canal de antena da error y tu HDHomeRun es modelo **EXTEND**, pon `mobile` en *Transcodificar* en Ajustes y el sintonizador lo convierte a H.264.

## 5. Agregar o arreglar canales de internet

- **Rápido:** en ☰ Ajustes pon la dirección de una lista M3U tuya (por ejemplo un archivo `.m3u` en tu repositorio, usando su enlace "Raw"). Esos canales se agregan a los incluidos.
- **Permanente:** edita `app/src/main/assets/canales.m3u` y haz `git push`.

Las televisoras a veces cambian sus direcciones. Si un canal deja de funcionar, busca la dirección nueva en
[iptv-org/streams/mx.m3u](https://github.com/iptv-org/iptv/blob/master/streams/mx.m3u). Usa de preferencia las que vienen de los servidores de la propia televisora y no las que son una IP suelta (esas suelen ser retransmisiones no autorizadas).

Canal 22 e Ingenio TV solo se ven desde México.

## Estructura

```
app/src/main/java/mx/nopal/bienchipocludo/
  MainActivity.kt       Pantalla, reproductor (Media3/ExoPlayer) y control remoto
  Fuentes.kt            HDHomeRun (descubrimiento + lineup.json) y lector de listas M3U
  AdaptadorCanales.kt   Lista de canales del panel
app/src/main/assets/canales.m3u   Canales de internet incluidos
.github/workflows/compilar.yml    Compila y publica el APK
```

La llave de firma (`app/tele.keystore`) va incluida a propósito para que las actualizaciones se instalen encima sin desinstalar. Es una app para uso personal, no la publiques en tiendas con esa llave.
