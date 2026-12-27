# Pixi Duo — guía para IAs (y personas) que trabajan en este repositorio

Responde y comenta siempre **en español** (el dueño escribe en español, a menudo desde el teléfono).
Actualiza este archivo con cada cambio que mueva piezas.

## Qué es

App de **pixel art** para Android repartida en **dos teléfonos que funcionan como uno** (sistema ChronOS,
carcasa 3D), hermana de DUAL Motion.

| Papel | Teléfono | Qué muestra |
|---|---|---|
| **Principal** (`view`, arriba) | Redmi 9S | **Cómo se ve** el dibujo (vista grande, fondo a elección), **herramientas**, **colores** y **capas**. |
| **Extendido** (`edit`, abajo) | Poco M8 Pro | **La mesa de trabajo**: dibujar, acercar con dos dedos, **deshacer y rehacer**, encuadrar, grilla. |
| **Un solo teléfono** (`solo`) | cualquiera | Todo junto (la mesa al centro, una vista chica sobre las capas). |

La app es de **pixel art**, con **animación por cuadros** y **texto en píxeles** (al estilo de DUAL Motion: línea
de tiempo, barra de reproducción con ▶ rojo, pantalla completa, papel cebolla). Aparte tiene un **modo 3D (cubitos)**, como las Formas 3D de Taller de Mods: el modelo se
pinta piso por piso en la mesa y en el principal se ve en 3D y se gira con el dedo (ver "Modo 3D").

## Reglas que no se rompen

1. **Paquete `cl.pixiduo`**: no cambiarlo. Es app aparte de ChronOS (`cl.mesadoble`) y DUAL Motion (`cl.dualmotion`),
   con su propia conexión (puertos **47840** TCP y **47841** UDP, anuncio `PIXIDUO`).
2. **Java, sin AndroidX ni librerías externas.** `minSdk 28`, `targetSdk 34`, AGP 8.5.2.
3. **Cada envío a `main` compila y publica** `PixiDuo.apk` en Releases (`.github/workflows/build.yml`).
   Antes de subir: `git fetch` + `rebase` sobre `main`. Cambios solo en `.md` no publican.
4. La llave `app/debug.keystore` es fija (la misma de ChronOS) para que cada versión se instale encima.
5. Textos para el usuario en español de Chile, cortos. Comentarios del código en español.
6. Deshacer y rehacer viven **en la mesa** (extendido o solo), no en el principal.
7. El modo 3D es un extra: no debe cambiar cómo funciona el pixel art. Cada modo se guarda en su propio archivo.

## Mapa del código (`app/src/main/java/cl/pixiduo/`)

- `PixiActivity` — elige el papel (pref `role`), arma las pantallas, diálogo de **tamaño al iniciar** (resoluciones
  típicas + personalizada; "Seguir con el dibujo…"), colores (muestra, alfa, paleta de 32, recientes, mezclador),
  capas, menú, exportar, conexión, guardado automático (`files/actual.json`, solo mesa y solo).
- `PDoc` — el dibujo: `w × h` (máx. 512), capas (`Layer`: nombre, visible, opacidad 0–255 y `cels` = un `int[]` ARGB
  sin premultiplicar POR CUADRO; 0 = la de más abajo) y `dur` (duración de cada cuadro en ms; su largo = cantidad de
  cuadros, máx. 400). `apply({op…})` y deshacer (200 pasos; el paso de píxeles guarda el `int[]` tocado).
  `compose(out, f, …)` = capas visibles del cuadro f con mezcla "sobre" (`over`); `onion` = papel cebolla;
  `frameKey(f)` = huella para rehacer solo las miniaturas que cambiaron. JSON: cada capa "px" (cuadro 1) + "fx" (los
  demás), base64 de los bytes ARGB comprimidos (Deflater); el documento "dur".
- `CanvasView` — la mesa: cuadritos de transparencia, grilla (cada 8 más marcada), zoom/encuadre con dos dedos,
  herramientas. Espera 90 ms antes de empezar un trazo (si llega el segundo dedo era un gesto). Ignora la palma
  (> 20 mm) y toques a menos de 4 dp del borde.
- `PreviewView` — cómo se ve (escala entera si cabe, sin suavizar); tocar cambia el fondo (cuadritos, blanco, negro,
  gris). También se usa para la miniatura de cada capa.
- `State` — herramienta, color, tamaño (1–4), capa, espejo, mezclar, relleno (lo decide el principal).
- `Export` — PNG a Imágenes › Pixi Duo (MediaStore; Android 9 con permiso), ×1…×32, todo o solo la capa actual.
  Proyecto `.pixi` = JSON del documento en gzip. Abrir acepta `.pixi` o una imagen (queda como una capa).
- `Net`, `LinkService`, `Updater`, `ColorMixer` — copiados de DUAL Motion y adaptados (mensajes `px*`,
  Releases de `edoloco/pixi-duo`, `PixiDuo.apk`).
- `Ui` — cristal blanco, panel violeta, íconos de herramientas de 12×12 píxeles.
- `Text` — letras de píxeles propias 3×5 y 5×7 (con ñ, tildes, ¿ ¡ y ♥; la 3×5 es solo mayúsculas) y letras del
  sistema sin suavizar a un alto en px (Normal, Negrita, Mono, Serif). `raster` da la máscara y el contorno de 1 px.
- `TimelineStrip` — tira de cuadros del principal (miniatura, número, ms; violeta = actual, rojo = el que suena;
  "+" al final agrega; mantener = menú del cuadro).
- `GifReader` — lee GIF (animado o no: transparencia, entrelazado, desecho 2 y 3) para reabrir lo exportado; cada
  cuadro del GIF es un cuadro de la animación. Si pasa de 512 px se achica al abrir.
- `Gif` — GIF89a en Java puro (paleta común ≤ 255 + transparente, LZW, desecho 2, repetir siempre).
- `Voxels` — modo 3D: dibuja el modelo girado (proyección paralela, pintor con `Canvas.drawVertices`, solo caras que
  miran a la cámara y no tapadas por un cubito opaco; luz fija por cara), plantillas (`TEMPLATES`: vacío, esfera,
  pirámide, hongo, casita → documento JSON), exportar imagen 3D recortada, tira de pisos y `.vox` (MagicaVoxel 150).
- `VoxelView` — vista 3D: un dedo gira, dos acercan, doble toque = isométrico; marca el piso actual y deja tenues (u
  oculta) los de arriba. En Android 9 se dibuja por software (drawVertices con hardware llega en Android 10).

## Herramientas

Lápiz, Borrador, Cubo de pintura (contiguo, color exacto), Cuentagotas (toma lo que se ve), Línea, Rectángulo,
Óvalo (contorno o relleno), Mover capa (corre la capa entera en el cuadro actual; lo que sale se pierde),
**Texto** (al elegirlo se abre el diálogo: texto de varias líneas, letra, alto, tamaño de píxel ×1–×4, contorno sin /
negro / blanco / otro, con vista previa; en la mesa el texto sigue al dedo centrado y queda donde se suelta: dos
órdenes `paint` con el mismo `g` = contorno y letras en un solo deshacer).
Opciones: tamaño 1–32 px (− número + ; tocar el número abre la lista; atajos 1 · 3 · 8 · 16), pincel **cuadrado o
redondo** (`st.round`, desde 3 px), **Espejo** (repite al otro lado, eje vertical), **Mezclar** (un color translúcido se mezcla
con lo que hay; apagado lo reemplaza, así se pueden pintar píxeles translúcidos), **Relleno** (rect./óvalo).

## Modo 3D (cubitos)

- Es el MISMO `PDoc` con `mode = 1`: cada capa es un **piso** (0 = abajo), `w` = ancho (x), `h` = fondo (fila 0 =
  atrás, la última = frente), cantidad de capas = alto. Máximo `PDoc.MAX3` = 64 por lado. Así lápiz, borrador, cubo,
  figuras, espejo, mover, deshacer y la sincronía funcionan igual en cada piso.
- Mesa: muestra solo el piso actual con el de abajo tenue (30 %) de guía (`composeSlice`); el cuentagotas toma del
  piso actual. Botones ▲ ▼ (cambiar de piso, avisa al principal con `pxLayer {l}`) y ⇡ (`copyBelow`).
- Principal: `VoxelView` en vez de la vista 2D, botones Iso / Frente / Lado / Arriba / Fondo / Ocultar arriba; la
  lista de capas se llama "Pisos". En solo, la vista chica pasa a 3D.
- Cambiar de modo (diálogo inicial con pestañas "Pixel art" | "3D (cubitos)", "Seguir con el pixel art / el 3D", o
  ☰ › Modo 3D / Volver al pixel art): el principal manda `pxMode {m, op?}`. La mesa (o solo) guarda el modo actual en
  su archivo (`files/actual.json` o `files/actual3d.json`, pref `mode`), carga el otro (o uno vacío: 32×32 / 16³),
  manda `pxFull` (las dos pilas de deshacer quedan vacías e iguales) y después aplica `op` con `submit` como
  cualquier orden (`new {w,h,d,m}` o `load` con la plantilla).
- Exportar en 3D: imagen como se ve (512/1024/2048 px, fondo transparente, con el ángulo de la vista 3D), pisos en
  una tira (×1/×4/×8) y `.vox`. `.pixi` guarda el modo (`"m":1`).

## Volver al tamaño original (quitar ampliación)

- Al exportar ×2…×32 cada píxel queda como un bloque. Al **abrir** un PNG o GIF, si mide más de 512 px se achica
  (`shrunk` en el JSON); y si `PDoc.detectScale()` encuentra que todo son bloques de k × k (en todas las capas y
  cuadros), pregunta si volver al tamaño original → orden `shrink {k}` (se puede deshacer).
- ☰ › Quitar ampliación (achicar)…: lo mismo sobre el dibujo abierto, más ÷2 ÷3 ÷4 ÷8 a mano (toma el píxel del
  centro de cada bloque: sirve aunque la imagen haya pasado por WhatsApp). Solo pixel art.

## Animación (pixel art)

- Cada capa tiene un dibujo por cuadro; todo lo que se pinta va al cuadro `st.frame` (las órdenes llevan `f`).
- Principal: bajo la vista, la barra oscura (⇤ ‹ ▶ › ⇥, ⤢ pantalla completa, velocidad ×1/×2/×½, ↻ repetir,
  ◐ papel cebolla), la tira de cuadros y ＋ ⧉ ⇠ ⇢ ✕ y la duración. En solo, todo eso va bajo la mesa.
  El último botón de la barra (▾ / ▴) minimiza el panel: queda solo la barra de reproducción y la vista (o la mesa,
  en solo) gana el espacio de la tira y los botones de cuadro (pref `animMin`, se recuerda).
  La reproducción corre en el principal/solo (`tick`, cada cuadro dura `dur/speed`); la vista y la pantalla completa
  muestran `shownFrame()`. La mesa no reproduce.
- Mesa: ‹ › cambian de cuadro y ◐ el papel cebolla (avisan al principal con `pxSel {f? l? on?}`). Papel cebolla:
  el cuadro anterior tenue y, con 2, también el siguiente azulado.
- Exportar con varios cuadros: este cuadro (PNG), GIF animado (×1–×16 hasta 2048 px, fondo transparente / blanco /
  negro; se arma en otro hilo) u hoja de sprites (una fila o cuadrícula, ×1/×4). En 3D no hay cuadros.

## Sincronía (igual que DUAL Motion)

- El **extendido es dueño del documento**: aplica cada orden con `doc.apply` y la reenvía `{t:"pxOp", op…}`. El
  principal aplica las mismas órdenes en el mismo orden (misma pila de deshacer).
- El principal **pide** órdenes: `{t:"pxReq", op:{…}}`. Al conectarse, el extendido manda `pxFull {doc}` y el
  principal su `pxState`. Si el principal eligió un tamaño antes de conectarse, lo pide al conectar (`pendingNew`).
- `pxState {tool,c,sz,rd,l,f,on,mi,bl,fs,tx,tf,ts,tst,tk,to}` (f = cuadro, on = papel cebolla, t* = texto); `pxPick {c}` (cuentagotas de la mesa → principal); `pxSel {l?,f?,on?}` (la mesa
  cambió de piso, de cuadro o el papel cebolla; `pxLayer` queda por compatibilidad); `pxMode {m, op?}` (principal → mesa: cambiar de modo).
- Mesa visible: `pxShow`, `pxHide`, `pxVis {on}` (con reintentos y aviso a pantalla completa, como DUAL Motion).
- `pxQuit` cierra los dos; `pxUpdate` / `pxMsg` actualizan los dos teléfonos.
- La capa elegida sigue a las órdenes de capas (`afterOp`, en principal y solo).

### Órdenes del documento
Todas las de píxeles llevan `f` (cuadro). `paint {l,f,c,b,p:[índices],g}` (un trazo = mismo `g` = un paso de deshacer; la mesa manda trozos mientras se dibuja
y no repite píxeles del mismo trazo), `fill {l,x,y,c,b}`, `shift {l,dx,dy}`, `clear {l}`, `flip {l,v}`,
`layerAdd {at}`, `layerDel {l}`, `layerMove {l,to}`, `layerDup {l}`, `layerMerge {l}` (con la de abajo),
`layerSet {l,name?,vis?,a?}` (no entra al deshacer), `frameAdd {at,src?}`, `frameDel {f}`, `frameMove {f,to}`,
`frameDur {f,ms}` / `{all:true,ms}`, `shrink {k}`, `new {w,h,d?,m?}`, `load {doc}`, `copyBelow {l}`, `undo`, `redo`.
Deshacer de píxeles guarda solo lo que cambió; el de capas guarda la lista de capas antes y después (las capas que
cambian son objetos nuevos).

## Pendiente / ideas

Selección y copiar/pegar, reemplazar un color en todo el dibujo, exportar MP4, interpolar entre cuadros,
paletas para importar (.hex/.gpl), cubo con tolerancia, rotar 90°. En 3D: girar el modelo 90°, abrir `.vox`,
pintar tocando la vista 3D.

## Chequeo rápido sin Gradle

`javac --release 17 -cp android.jar -d /tmp/out app/src/main/java/cl/pixiduo/*.java` (android.jar de API 28+;
el código no usa `R`).
