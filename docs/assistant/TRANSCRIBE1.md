# Dictado de títulos mediante Gemini Transcribe 1

En Android, Tareas tiene un botón Voz junto a la creación de tareas y subtareas.
La primera ejecución requiere una prueba con la frase ficticia «Revisar el
cuaderno azul». El audio sí contiene la voz del usuario: la interfaz informa
esto y pide autorización explícita antes de enviar cada clip a Google.
Si la validación coincide, se habilita el dictado manual por 30 días.

Se capturan hasta 15 segundos PCM mono de 16 kHz en memoria, sin archivo
persistente, sin micrófono en segundo plano. Una pulsación independiente
confirma el envío. Se usa Interactions API, audio inline, store:false y modo
verbatim. Google puede aplicar sus condiciones de tratamiento del Free Tier;
store:false no implica que Google nunca procese o conserve datos por otras
razones. Solo se envía el clip, no los datos de tareas existentes. La salida
se limita al campo de título editable. No se crean tareas sin pulsar Añadir.

Presupuesto propio del móvil: 15 solicitudes al día (fecha del Pacífico);
se reserva cada intento antes de enviar, sin reintento automático, con pausa
ante HTTP 429. El contador del PC sigue siendo independiente.

Instalación: Instalar-Transcribe1-Samsung.cmd. Prueba de contrato local sin
llamadas a Google; la compatibilidad real se confirma desde el Samsung.
