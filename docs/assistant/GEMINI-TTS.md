# Informes hablados con Gemini 3.8 Flash TTS

En el PC, Validar-Gemini-TTS.cmd hace una comprobación ficticia y registra
su resultado en el contador compartido. El contrato usa Interactions API,
una voz predefinida (Kore), estilo calmado y WAV PCM de 24 kHz.

En la revisión web, "Copiar comando de audio Gemini" copia un comando de
PowerShell para Escuchar-Informe-Gemini.cmd con el ID del informe seleccionado.
El comando requiere una validación ficticia reciente, presupuesto y
confirmación de Free Tier. Lee el informe existente de Firebase sin
modificarlo. Solo sintetiza un texto generado de totales de hábitos, tareas
y minutos de Focus; los registros desconocidos se identifican como tales.
El texto de análisis, notas, nombres, fechas del informe y finanzas no
forman parte de la solicitud.

Límite inicial PC: cinco solicitudes TTS por día de cuota, dentro del
presupuesto compartido. No hay generación automática ni reintentos. Se
reserva antes de llamar y se reutiliza el mismo WAV local si ya existe.
Los audios quedan en web/agent-state/report-audio, fuera del hosting y del
repositorio; contienen métricas agregadas personales. Pueden escucharse
desde el explorador de archivos. No están cifrados; el usuario puede
borrarlos localmente cuando ya no los necesite. store:false no garantiza
que el proveedor no conserve datos bajo sus términos.

En Android: Estadísticas → Resultados o una revisión guardada → Escuchar con
Gemini. La primera prueba es ficticia; después se muestra el texto exacto
antes de enviarlo. Tres solicitudes por día de cuota en el móvil, dentro
de un contador independiente del PC. La reproducción es manual y el audio
se conserva solo en memoria del diálogo; salir de la pantalla lo descarta.
Instalar-GeminiTTS-Samsung.cmd ejecuta las pruebas locales antes de actualizar
la aplicación principal. Las validaciones reales del PC y del teléfono son
independientes.
