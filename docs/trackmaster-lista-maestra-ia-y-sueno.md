# Continuar TrackMaster en Android y PC

Parte de la sincronización de tareas y del calendario propio de TrackMaster. Implementa y verifica cada etapa. Conserva los registros y los vínculos de Agenda.

## Lista maestra y diseño

Crea una lista maestra inspirada en la organización de Notion, con una tabla de filas expandibles para subtareas en PC y una vista adaptada a pantallas pequeñas en Android. Permite editar, buscar, filtrar y ordenar por prioridad, proyecto, área, fecha límite y estimación en ambos dispositivos. Las tareas antiguas deben seguir disponibles con sus campos nuevos vacíos. Mantén separados la entrega, el día elegido para trabajar y la reserva de tiempo, también para cada microtarea.

Usa Android como referencia visual del PC. Comparte colores, tipografía, espaciados, botones y estados. Adapta la navegación al teclado, al ratón y a pantallas grandes. Retira Mood Tracker de Inicio y conserva su módulo e historial.

Corrige el botón final al registrar ingresos y gastos en Android. Comprueba que se vea completo y guarde una sola vez, también con teclado, desplazamiento y pantallas pequeñas.

## Subtareas diarias con IA

Usa Gemini como primera opción y mantén la posibilidad de integrar otro proveedor. Protege la clave y usa el contexto local de TrackMaster. Durante la primera apertura diaria en Android, revisa las tareas pendientes nuevas o cambiadas. En el estreno, incluye las anteriores sin marca de revisión.

Genera pasos accionables para tareas que no tengan subtareas y añade solo pasos que falten en las demás. Incluye el botón **Prompt** junto a las subtareas. Guarda sus instrucciones y úsalas en la siguiente revisión. Si cambia el título o el prompt, actualiza únicamente las subtareas de IA pendientes. Conserva las manuales, las completadas y los vínculos existentes. Registra la versión revisada después de guardar y asegúrate de que los reintentos no dupliquen pasos. Sincroniza los resultados con PC.

## Sueño y revisión semanal

Estima el sueño de 22:00 a 09:00 a partir del último apagado de pantalla de la noche y el primer desbloqueo del día siguiente. Reutiliza los eventos disponibles del sistema para evitar servicios permanentes, sondeos continuos y alarmas. Guarda solo la estimación y sus dos marcas horarias. Distingue noches sin datos y muestra que se trata de una estimación por uso del dispositivo.

Añade a Inicio una tarjeta gráfica **Horas dormidas anoche** con duración y horas estimadas. En Estadísticas, permite consultar el historial de sueño de los últimos siete días, por semana, mes, trimestre, semestre y año. Los promedios deben indicar su cobertura y excluir las noches sin datos.

Genera con Gemini una sola revisión de métricas cada domingo. Resume los últimos siete días e incluye el sueño estimado cuando haya datos. Guarda el informe en Estadísticas y envía una notificación en Android que abra esa revisión concreta. Si el domingo no abro la app, completa la revisión y la notificación una sola vez en la siguiente apertura. La revisión diaria se aplica únicamente a las subtareas.

El mismo ciclo semanal debe resumir el contexto local con información de tareas y revisiones, conservar lo relevante y limitar su crecimiento. Usa ese contexto para crear automáticamente objetivos y planes editables y vinculados a tareas existentes. Evita objetivos duplicados y protege el historial. Mantén los registros de diario, ánimo y finanzas fuera del contexto.

## Verificación

Comprueba las ediciones PC ↔ Android y la preservación de subtareas y reservas antiguas. Prueba el botón de gastos e ingresos con teclado. Verifica que reeditar un prompt solo actualice los pasos de IA pendientes. Prueba el cálculo de una noche, la ausencia de datos, los periodos de Estadísticas y que, tras varias aperturas o un fallo de red, exista una sola revisión y notificación semanal. Indica qué se comprobó en el teléfono y qué necesita una clave de Gemini o actualizar las reglas de Firebase.
