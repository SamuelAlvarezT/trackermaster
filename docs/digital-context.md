# Centro de Contexto Digital

## TrackMaster en PC

1. En Brave, abre `brave://extensions` y activa el modo de desarrollador.
2. Pulsa **Cargar descomprimida** y selecciona la carpeta `web/brave-context` de este proyecto.
3. Ejecuta `Iniciar TrackMaster PC.cmd`, inicia sesión y abre **Contexto digital** en el menú lateral.

**Analizar ahora** actualiza el resumen local. La extensión también busca un resumen del día cada hora mientras Brave puede ejecutar extensiones y al volver a iniciar Brave. Guarda hasta 32 días con conteos y temas. Las sugerencias también aparecen dentro del Asistente personal.

**Organizar Brave** combina la agrupación por tema y ventana con el orden alfabético de los marcadores dentro de sus carpetas. Puedes ejecutar ambas acciones por separado. Brave pide confirmación antes de aplicar los cambios. Los grupos existentes, las pestañas fijadas y los enlaces duplicados se conservan.

Al confirmar **Organizar Brave**, TrackMaster solicita sugerencias a Gemini y las muestra en el Asistente personal y en Contexto digital. Usa el análisis posterior, los títulos y las direcciones de hasta ocho pestañas recientes, y las métricas y el texto del informe disponible. Las direcciones incluyen el dominio y la ruta. Puedes añadir una nota privada en el Asistente y también consultar Gemini desde allí. Cada consulta usa la cuota del agente de TrackMaster. La versión 1.1.0 de la extensión incluye los títulos y las direcciones. Si ya la tienes cargada, pulsa su botón de recarga en `brave://extensions` y recarga TrackMaster.

**Iniciar seguimiento** activa el muestreo de la aplicación en primer plano de Windows mientras el lanzador está abierto. Tras dos minutos sin interacción, las muestras cuentan como inactividad. Los tiempos son aproximados y se guardan en `%LOCALAPPDATA%\TrackMaster\windows-context.json`. El historial muestra totales de hoy y de los últimos 7 o 30 días. Puedes clasificar cada aplicación como productiva o de distracción.

## TrackMaster en Android

Abre **Contexto digital** desde el inicio. Android solicitará acceso a estadísticas de uso, agenda o micrófono cuando actives la función correspondiente. El dictado usa el servicio de reconocimiento del dispositivo cuando está disponible. Desde la misma pantalla puedes consultar las estimaciones de sueño existentes, buscar tareas, hábitos y notas con AppSearch a partir de Android 12 y autorizar lecturas de pasos, sueño y ejercicio de Health Connect a partir de Android 14.

Los datos de estas consultas permanecen en el dispositivo.

**Sueño y movimiento** permite autorizar y activar por separado la detección de sueño y los cambios de actividad de Google Play Services. **Recordatorio al llegar a un lugar** permite configurar un aviso para entrar en un radio de 150 metros, con permisos de ubicación y notificaciones. **Escáner de documentos** exporta un PDF donde elijas guardarlo. **Escritura a mano** usa un modelo descargable de español para reconocer los trazos en el dispositivo.

## Comprobaciones locales

Desde `web`, ejecuta `node --test brave-context/organizer.node-test.mjs`, `npm test` y `npm run build`. Para compilar Android, ejecuta `gradlew.bat :app:assembleDebug` desde la raíz.
