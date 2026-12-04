# Graxb-App

Grabador de pantalla ligero para Friday Night Funkin' V-Slice (Android 10+).

- Bolita flotante: toca para abrir ● grabar/■ parar, 📷 captura y ✕ cerrar (se puede arrastrar).
- Audio interno del dispositivo (AudioPlaybackCapture) + codificación H.264/AAC por hardware.
- Calidad automática según RAM/núcleos: gama baja 540p·30FPS·2.5Mbps, media 720p·30FPS, alta 1080p·60FPS.
- Guarda en `Movies/Graxb` y `Pictures/Graxb`.
- Compila el APK con GitHub Actions: pestaña Actions → Build Graxb APK → artefacto `Graxb-APK`.

Nota: algunos juegos/apps bloquean la captura de su audio; en ese caso se graba solo video.
