# TrackMaster · Centro de IA

## Probar sin servicios de pago

La web continúa utilizando la cuenta de Firebase del propietario. Abre Asistente personal para ver el estado del agente, las revisiones y los controles de calidad. Sin una primera sincronización y sin informes reales algunas tarjetas permanecen vacías. El centro no muestra valores de prueba como consumo real.

En Android, abre Configuración y busca Centro de IA. Las llamadas de subtareas y revisiones se espacian y comparten un contador local por modelo. Flash Lite admite hasta 350 solicitudes locales diarias y Flash 3.8 hasta 15. Se contabilizan intentos antes de salir a la red. Los tokens solo se suman si la respuesta los informa. Una pausa por HTTP 429 puede dejar tareas para la próxima apertura. El asistente de tareas del teléfono conserva su opción de enviar títulos, instrucciones, memoria y contexto de lectura. Desactívalo si contienen información personal. Nunca pegues una clave en un campo de instrucciones.

El agente de PC o Linux contabiliza sus propias llamadas, incluidos fallos, memoria, auditoría y Ollama. Revisa el límite del proyecto en AI Studio porque el móvil, el agente y otros clientes pueden usar el mismo proyecto. El cambio de día usa la zona de Los Ángeles. El calendario de revisiones usa Bogotá.

## Preparar el agente

Sigue la configuración de cuenta separada en SETUP.md. La clave del escritor Android no pertenece al agente. Usa el ejemplo de web/agent/config.example.json. El programa de Windows conserva DPAPI. El paquete Linux usa credenciales de systemd. Ejecuta solo un programador por conjunto de datos.

| Ajuste | Comportamiento |
| --- | --- |
| model | Modelo para informes diarios. La configuración antigua de Flash Lite 2.5 se actualiza a 3.5 en ejecución. |
| advancedModel | Primera opción para informes semanales y mensuales. El segundo modelo actúa de respaldo si falla el primero. |
| dailyLimit | 6 intentos por defecto. Usa 0 para generar únicamente plantillas. Máximo de 120 por día y 12 por ejecución. |
| compare | Con true se solicita una segunda versión al otro modelo. La primera válida se conserva como informe principal. |
| memory | Con true genera vectores de métricas de periodos completos y busca revisiones similares dentro de la misma frecuencia. |
| analyst | Con true envía métricas semanales cerradas al agente remoto de Antigravity en vista previa. |
| localModel | Nombre de un modelo ya descargado en Ollama. Selecciona ollama en ambos campos de modelo y desactiva memory y analyst para evitar llamadas de IA externas. |

Los vectores se conservan en el directorio de estado, hasta 180 por frecuencia y conjunto de datos. El agente envía solo recuentos de tareas, hábitos sin nombres y tiempo de enfoque, más indicadores de cobertura y variaciones. Las finanzas siguen formando parte del informe local. Antigravity recibe únicamente el resumen numérico y ninguna credencial de Firebase. Su límite de 8.000 tokens se comprueba por pasos y puede superarse. Verifica la disponibilidad en tu cuenta antes de habilitar estas opciones.

Las evaluaciones Útil y Mejorable se guardan en el navegador. La validez automática comprueba estructura y contenido básico. No comprueba que un consejo sea correcto. Revisa ambas respuestas con los mismos datos antes de escoger un modelo. El botón de avisos funciona con el panel abierto. Dictar depende del reconocimiento de voz del navegador y puede transmitir audio al proveedor del navegador. Las respuestas son de texto y se calculan con los informes cargados. No hay escucha permanente.

## Preparar Linux en una VM propia

Desde web, ejecuta `npm run package:linux`. El archivo agent-state/trackmaster-linux.tar.gz contiene solo código del ejecutor, manifiestos, ejemplo sin credenciales y unidades de systemd. No contiene el panel web, el APK, tus claves ni el historial.

En una VM Linux con systemd, Node 24 o posterior en /usr/bin/node y npm, extrae el paquete en un directorio vacío y ejecuta `sudo sh deploy/install.sh`. Revisa el script antes de instalarlo en una máquina con una versión previa. No aprovisiona una VM, no abre puertos y no activa tareas automáticamente.

1. Edita /etc/trackmaster/config.json con los valores de Firebase y los UID de propietario y agente. En Linux se ignora secretFile.
2. Crea /etc/trackmaster/agent.json con propietario root y permisos 0600. Es un objeto JSON con email, password y, opcionalmente, geminiKey. Usa una cuenta de agente separada. No introduzcas credenciales en el repositorio ni en la línea de comandos.
3. Para comprobar la configuración sin enviar datos a modelos, fija dailyLimit en 0. Ejecuta `sudo systemctl start trackmaster.service`. Esta acción publica informes locales en Firestore. Revisa `sudo journalctl -u trackmaster.service -n 30`.
4. Con el programador de Windows detenido, habilita `sudo systemctl enable --now trackmaster.timer` cuando quieras activar las revisiones de las 08:00 y los domingos a las 20:00, hora colombiana. Comprueba `systemctl list-timers trackmaster.timer`.
5. Para volver a Windows detén el temporizador con `sudo systemctl disable --now trackmaster.timer`, espera a que termine el servicio y reactiva el programador original.

El estado queda en /var/lib/trackmaster. Para Ollama mantén el servicio en 127.0.0.1:11434. El agente no descarga modelos. Comprueba recursos antes de instalar uno. No es necesario exponer el servidor al público.

## Copias de seguridad de Android

En Configuración introduce y confirma una contraseña de 12 a 256 caracteres. Guarda la contraseña en un lugar independiente. Si la pierdes no hay recuperación. La contraseña local se protege mediante Android Keystore. Cada copia usa una sal aleatoria y PBKDF2-HMAC-SHA256 con 600.000 iteraciones. El formato TMB autentica los bloques con AES-GCM y exige un bloque final. El ZIP temporal se elimina al terminar la operación.

Al activar el cifrado se aplica a futuras exportaciones y copias internas, incluidas las que se realizan al abrir la app según la frecuencia seleccionada. Las copias anteriores permanecen intactas. Exporta el archivo .tmb fuera del teléfono para protegerte de una pérdida del equipo. No hay subida automática a Oracle. Para revisar una copia escribe su contraseña original y pulsa Abrir .tmb. La restauración conserva la vista previa y exige confirmación. Usa la importación ZIP normal para archivos antiguos.

## Verificación local

En web ejecuta `npm test`, `npx tsc -p tsconfig.agent.json` y `npm run build`. Las pruebas de proveedores usan respuestas simuladas y no necesitan credenciales. La prueba de Android se llama SealedBackupTest. Prueba siempre la recuperación en una instalación aislada antes de sustituir una copia importante.
