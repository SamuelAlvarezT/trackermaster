# Beneficios estudiantiles de TrackMaster

La sección se abre en Inicio de Android, tanto en diseño clásico como moderno, y encima de la agenda o módulo de la web. El primer catálogo tiene fecha del 24 de diciembre de 2026. Cada cierre conserva datos públicos, sin perfiles, correos ni datos de uso. La marca de lectura es local a cada instalación o navegador.

## Conectar Firebase en Windows

1. Abre Configurar-agente.cmd en la raíz del proyecto con tu usuario habitual. El asistente abre Brave. Inicia sesión en la consola con la cuenta administradora del proyecto que figura en web/.env.local.
2. En Authentication, en Método de acceso, habilita Correo electrónico/contraseña si está desactivado. Introduce en la consola local un correo nuevo que controles, exclusivo para el agente. El asistente genera una contraseña aleatoria y la guarda mediante DPAPI bajo tu perfil. Para recuperar la cuenta necesitas acceso a ese buzón. Nunca envíes claves por chat.
3. En Firestore crea la colección privateCloud si no existe y el documento agent. Agrega los campos de texto uid y ownerUid que muestra el asistente. Si ya hay otro agente, detente y comprueba qué cuenta utiliza. Conserva intacto el documento owner.
4. Confirma con LISTO. La publicación comprueba que el usuario sea el agente y que exista una sincronización previa de Android. Si falla, revisa las reglas ya desplegadas de reports frente a firestore.rules. No abras acceso público. Puedes volver a ejecutar el asistente si guardaste la configuración.
5. La confirmación final requiere que el agente pueda volver a leer el mismo contenido. Para probar la recepción tras un cambio, abre Inicio en Android con la cuenta propietaria sincronizada y la web local con la misma cuenta. Compara fechas. Los cambios pendientes aparecen como Nuevo informe.

Las reglas del agente existente también permiten leer ciertas métricas personales y crear propuestas. La publicación de beneficios solo consulta el identificador del conjunto activo y su propio informe. No se programa el análisis de hábitos ni se activa facturación. Si necesitas revocar al agente, deshabilita esa cuenta en Authentication y retira su autorización administrativa en privateCloud/agent.

## Operación mensual

Tras la entrega inicial, el asistente intenta registrar la tarea de Windows TrackMaster Beneficios. Reintenta la publicación de archivos actualizados al iniciar sesión y a las 11 a. m. Solo vuelve a publicar cuando cambia el contenido. El recibo local se guarda en web/agent-state. La investigación mensual y estos reintentos de entrega son independientes.

La tarea de ChatGPT revisa fuentes el día 1 a las 9 a. m. de Bogotá. Requiere acceso al proyecto del PC. Intenta consultar Gemini en Brave si la sesión de AI Plus está disponible y verifica la información con búsquedas en fuentes oficiales. El plan no proporciona automáticamente claves de Gemini API.

El catálogo editable está en web/src/beneficios.json. Cada fila contiene grupo, título, explicación y enlace HTTPS. Los informes van del mes más reciente al más antiguo en reports, con month en formato AAAA-MM y listas de textos plus y minus. Solo se añaden cuando hay novedades verificadas. Deben incluir fuente, fecha y efecto práctico. Si no hay novedades se actualiza la fecha de revisión y se conserva el historial.

Desde la raíz, node web/agent/beneficios.mjs valida, archiva el cierre mensual, actualiza el recurso de Android, publica en Firebase si está configurado e intenta una entrega local USB en modo desarrollo. Para comprobar las dos copias usa node web/agent/beneficios.mjs --check. La web local lee el catálogo al compilar y escucha el documento reports/student-benefits del conjunto activo. Android consulta el documento al volver a Inicio y conserva el último catálogo recibido. Los dispositivos necesitan la primera actualización de la interfaz. Un cambio del conjunto de datos requiere una nueva publicación.

El catálogo no sustituye la verificación individual de las ofertas. Para priorizar, empieza por GitHub Education, Figma Education y las pruebas de Firebase. Reserva Azure para cuando tengas una prueba de servidor definida.
