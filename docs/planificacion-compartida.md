# Lista maestra, Hoy y Calendario en TrackMaster

El objetivo es planificar en PC y ejecutar y ajustar en Android. El calendario propio administra los horarios desde el comienzo. Google Calendar puede conservar compromisos externos mientras se decide si se necesita consultar su disponibilidad.

## Primer incremento en el código local

En Android se entra por Tasks → Agenda. En la web se entra por Agenda. Las dos vistas requieren una cuenta propietaria y un primer envío completo. El 16 de diciembre de 2026 se publicaron solo las reglas de Firestore. La web actualizada se usa con el lanzador local.

Prueba real en Samsung A33 y Brave, 16 de diciembre de 2026. Se creó TM-Sync-1612-PC en Agenda y se completó en el móvil. Se creó TM-Sync-1612-A en el móvil y se completó en el PC. Las dos aparecieron en Completadas en PC y salieron de Pendientes en Android. El primer envío había finalizado. El contador puede volver a crecer cuando hay una sesión de Focus en curso.

La agenda referencia las tareas y pasos de Android. El PC permite elegirlos para un día y administrar compromisos y bloques. Desde Lista maestra se pueden enviar solicitudes de creación, adición de pasos, cierre y reapertura. El botón Focus de una elección abre el temporizador con esa tarea o paso.

El PC deja las solicitudes en `users/{uid}/plans/{dataset}/requests`. Al estar en primer plano, Android revisa las solicitudes aproximadamente cada 30 segundos después de sincronizar. Una transacción local guarda cada cambio junto con el comprobante de la operación. Si se interrumpe el envío de la confirmación, el teléfono puede repetirla sin duplicar la tarea. Si la tarea cambió de versión o hay una edición local pendiente, se comunica un conflicto para que el usuario revise la versión reciente. La tarea aparece en el PC cuando Android publica el registro. La cola de solicitudes y los reportes de progreso también dependen de la disponibilidad de Firebase.

Las elecciones y las reservas se guardan en `users/{uid}/plans/{dataset}/entries`. Cada elección tiene una clave por día y actividad. Las reservas tienen claves independientes. Una transacción comprueba la revisión antes de editar o borrar. Los pasos usan identificadores estables y las elecciones conservan la clave original por compatibilidad. Una restauración que cambie el conjunto de datos aísla la agenda anterior y requiere un proceso de recuperación de esos vínculos.

La disponibilidad web parte de una jornada editable de 08:00 a 18:00, por sesión, y descuenta la unión de los bloques del día. Los horarios son locales, con el supuesto de que ambos dispositivos comparten zona horaria. La semana permite alternar entre vista compacta y por horas. Al arrastrar un bloque se abre la edición con intervalos de 15 minutos. Se comprueban los cruces de la semana visible y se guarda solo al confirmar. Quedan pendientes las series recurrentes y el manejo de zonas distintas.

## Lista maestra en Room 22, Android y PC

- Impacto e importancia admiten valores de 1 a 5 o pueden quedar sin valorar. La urgencia sigue la fecha de entrega. La matriz considera alto un impacto de 4 o 5 y bajo un esfuerzo de hasta 60 minutos. Las tareas sin ambos datos se agrupan juntas.
- Cada paso admite su propia estimación de 1 a 1440 minutos. Elegir una actividad para un día propone su estimación y conserva la entrega. Proyecto y área ofrecen los nombres ya usados y permiten escribir uno nuevo. Los filtros cubren entregas vencidas, ese día, los siete siguientes, el resto del mes, más adelante y sin fecha.
- Las dependencias se guardan entre tareas. Android valida el grafo completo dentro de la transacción, tanto para ediciones locales como para solicitudes de PC. Desde Android se pueden vincular tareas con objetivos existentes de tipo «Tareas completadas».
- Room conserva los identificadores de pasos existentes y convierte el identificador implícito `legacy-índice` en un valor guardado. Android y PC resuelven documentos antiguos y documentos con `stepId`. Las reglas actualizadas admiten añadir el identificador a una reserva o elección existente con una revisión nueva, conservando la fecha, el horario y la clave de la elección. Android recorre las entradas existentes en páginas cada vez que abre el cliente con sincronización activa. Con las reglas anteriores se conserva el formato posicional. El reordenamiento y la eliminación individual requieren desplegar las reglas y verificar la migración en ambos equipos.

Archivos de esta fase.

- Pantallas Android · `TasksScreens.kt`, `TaskDetailsDialogs.kt`, `TaskImpactDialog.kt` y `PlannerScreen.kt`.
- Dominio y Room · `Models.kt`, `TaskImpactMatrix.kt`, `TaskPlanning.kt`, `Entities.kt`, `Daos.kt`, `TaskPlanningMigration.kt`, `TrackermasterDatabase.kt` y esquema exportado `22.json`.
- Persistencia y sincronización · `Mappers.kt`, `Repositories.kt`, `LifeRepository.kt`, `CloudSyncStore.kt`, `CloudSyncManager.kt`, `PlannerRepository.kt`, `DataModule.kt`, `BackupCoordinator.kt`, `RestoreBootstrap.kt` y `firestore.rules`.
- PC · `Planner.tsx`, `planner.css` y `task-impact.ts`.
- Pruebas · `TaskImpactMatrixTest.kt`, `PlanningMigrationTest.kt`, `CloudSyncStoreTest.kt`, `Planner.test.ts`, `App.test.tsx`, `task-impact.test.ts` y `firestore.rules.test.ts`.

Validación de esta fase.

- PC compiló con TypeScript y Vite. Pasaron 156 pruebas web y 20 pruebas de reglas en el emulador de Firestore.
- Android generó el esquema Room 22 y compiló el APK. Pasaron 138 pruebas de dominio, 3 de migraciones Room y 9 del almacén de sincronización. La prueba 21→22 conservó la fecha, el esfuerzo y el vínculo de hábito de una tarea de prueba.
- El Samsung A33 aceptó la actualización sobre la instalación existente con `adb install -r`. Coincidieron el certificado y el hash del APK. Se abrieron Tasks y la matriz de impacto y esfuerzo desde el teléfono.
- Las reglas de migración se publicaron en Firestore. La agenda de la cuenta estaba vacía, tanto en el conjunto activo como en los anteriores. Android migró una elección de prueba de 37 min y una reserva de 09:13 a 09:36. En el Samsung y en Brave se comprobó que ambas seguían asociadas al mismo paso. Firestore confirmó que se conservaron sus claves, fecha y duración. Los dos registros temporales se retiraron y se confirmó que la agenda volvió a quedar vacía. El vínculo con objetivos personales está disponible desde Android.

## Fase 2. Orden, importancia y carga diaria

- El orden manual y la marca «Importante» se comparten mediante el documento del día. Las elecciones y los bloques conservan sus propias claves y revisiones. La agenda existente sigue disponible con las reglas anteriores y habilita estos controles cuando puede leer el documento del día.
- La carga muestra los minutos ocupados, el esfuerzo pendiente sin reservar y el tiempo disponible o la sobrecarga. Se cuentan una sola vez los minutos ocupados. Un cruce entre actividades diferentes ocupa calendario, pero esos minutos no descuentan el esfuerzo de ninguna de las dos. Android usa una jornada de 08:00 a 18:00 y PC conserva su jornada editable.
- Las sugerencias locales consideran la urgencia, el impacto, la importancia, las dependencias y el esfuerzo. Se presentan para revisión antes de elegir la actividad.
- Las reglas de orden e importancia del documento del día se publicaron y se verificaron contra las reglas activas. El primer APK de la Fase 2 se instaló en el Samsung A33 con `adb install -r` y coincidieron firma y hash.

### Reprogramar, revisar y trabajar sin conexión

- Reprogramar propone el día siguiente y permite elegir otro. Mueve la elección y su marca de importancia en una transacción, conserva la entrega y las reservas, y avisa si el destino ya tiene la actividad, está cerrado o queda después de la entrega. En PC también se avisa de sobrecarga cuando el destino está en la semana visible.
- El cierre diario guarda las actividades hechas, pendientes y sin estado disponible, además de los minutos previstos y pendientes. Se puede reabrir el día para editar las elecciones. El calendario conserva su edición independiente.
- Android calcula los hábitos pendientes con sus excepciones y metas vigentes. PC recibe un resumen por identificador y muestra cada hábito una vez. Los hábitos con duración aportan al cálculo de carga. Los demás se indican sin estimación de tiempo.
- Las elecciones nuevas se guardan en el dispositivo sin conexión. Se reintentan cuando TrackMaster vuelve a conectarse, con una clave por fecha y actividad. Si la cuenta ya tiene una elección diferente, la copia local queda señalada para revisión o descarte. La edición y eliminación de registros sincronizados, la reprogramación y el cierre usan transacciones con conexión.

## Fase 3. Calendario compartido

- Las vistas de día, semana y mes muestran los mismos bloques de TrackMaster. Desde el mes se puede abrir un día. En Android se mueve un bloque desde «Editar o mover». PC conserva el arrastre en la vista por horas y permite confirmar la fecha y la hora antes de aplicar el cambio.
- Un bloque puede ser fijo o flexible y clasificarse como estudio, trabajo, descanso o general. Las reservas siguen enlazadas a la tarea o al paso. Un hueco sugerido se calcula dentro de la jornada y se aplica cuando se guarda el bloque.
- Las series son diarias, de lunes a viernes, semanales o mensuales, con fin opcional. Una serie mensual del día 31 omite los meses que carecen de ese día. Se puede editar la serie, mover u omitir una ocurrencia o terminarla desde una fecha. Mover una ocurrencia guarda su excepción y su bloque nuevo en una sola transacción.
- En Android, «Agenda del dispositivo» reutiliza el acceso de solo lectura del Centro de Contexto Digital. En PC, el Centro de Contexto abre archivos `.ics` en la pestaña. Los eventos externos cuentan para huecos y cruces según su disponibilidad. El archivo y los títulos externos se consultan localmente en cada dispositivo.
- La jornada inicial es de 08:00 a 18:00 y se guarda en cada dispositivo. Los bloques compartidos usan las horas locales. Los eventos externos con zona horaria conocida se muestran en la hora local del dispositivo.
- Pasaron 167 pruebas de PC, 143 pruebas unitarias de Android y 24 pruebas del emulador de Firestore. Se verificó en el emulador que mover una ocurrencia conserva su vínculo con el paso y el horario de la serie. Brave abrió la compilación de PC en un perfil aislado. Las reglas activas se cotejaron con la versión probada.
- El APK del Samsung se actualizó sobre la instalación existente, con comprobación de firma y hash. En el teléfono se recorrieron las vistas de día, semana y mes y se abrió el menú de recurrencia. La cita de prueba se canceló.

## Fase 4. Focus vinculado a la agenda

- En Android, el botón Focus de una elección abre el temporizador con el nombre, los minutos elegidos y la reserva de esa tarea o microtarea. Iniciar, pausar y terminar usan el temporizador existente. Una sesión parcial conserva el tiempo efectivo y el estado de la tarea solo cambia desde sus controles de cumplimiento.
- Room 23 añade los datos del vínculo a la sesión. El historial anterior conserva su categoría y vínculo con hábitos. Las sesiones nuevas usan el identificador estable del paso y el mismo canal de sincronización de Focus.
- Android y PC muestran las sesiones acumuladas y proponen el tiempo restante. El ajuste de minutos pasa por el editor de la elección. Para comparar con lo planeado se cuenta la estimación y reserva inicial una vez por actividad y fecha.

## Fases 5 y 6. Balance y asistente

- **Agenda → Balance** ofrece el cierre del día, el balance semanal o mensual, Focus frente al período anterior, actividades de alto impacto completadas, tiempo efectivo por impacto y actividad, reprogramaciones y sobrecarga en cierres medidos.
- Los movimientos nuevos registran la reprogramación en la misma transacción que mueve la elección. El registro histórico comienza con esta versión. Los cierres antiguos pueden carecer de una medición de sobrecarga.
- **Estadísticas → Revisiones → Balance de planificación** abre el mismo balance en Android. PC lo ofrece en el asistente. Las sugerencias de prioridad y carga se calculan localmente con los datos de la agenda.
- Android incluye los objetivos existentes y el bienestar digital cuando hay cobertura y aplicaciones clasificadas como distractoras. También resume los días con datos de sueño, hábitos y Focus. PC cruza Focus con los datos de sueño ya compartidos y conserva las secciones de hábitos y Contexto Digital del asistente. El cálculo describe observaciones y usa las fuentes configuradas por la persona.
- Validación. La migración 22 → 23 conservó sesiones anteriores. Una prueba registró dos sesiones ligadas al mismo paso y confirmó que el tiempo de pausa se excluye, la reserva se cuenta una vez y el paso sigue pendiente. En PC se verificaron el balance semanal y mensual con datos de prueba y el arranque de la compilación en Brave. Las reglas en producción coinciden con las que pasaron las 25 pruebas del emulador.
- Compilaron Android y PC. Pasaron 166 pruebas unitarias de Android y 172 de PC. En el Samsung A33 se comprobó la firma del APK de las fases 4–6 y se verificó el hash tras actualizar la instalación existente.
- Prueba con Samsung A33 y Brave, 1 de enero de 2027. Focus se inició desde Agenda para «Prueba Focus TM 4387 · Paso temporal 4387». El historial del teléfono registró una sesión parcial de 01:05. En la Agenda autenticada de PC, la misma microtarea mostró una sesión, un minuto efectivo y el ajuste sugerido a 24 minutos. La microtarea de prueba siguió pendiente.
- Puntos de entrada. Android usa `PlannerScreen.kt`, `PlanningDashboard.kt`, `FocusScreens.kt` y `InsightsScreens.kt`. PC usa `Planner.tsx`, `PlanningOverview.tsx` y `Review.tsx`. El almacenamiento se apoya en `FocusProgressRepository.kt`, `FocusPlanningMigration.kt`, `PlannerRepository.kt` y `firestore.rules`.

## Qué se puede aprovechar

| Módulo | Android | PC y datos compartidos | Siguiente paso |
| --- | --- | --- | --- |
| Tasks | Captura, fecha y hora opcional, pasos, filtros y archivo | Consulta de la copia sincronizada y solicitudes desde Agenda en la nueva versión | Dar a cada paso un identificador permanente y permitir editar la ficha completa |
| Inicio | Resumen y revisión de ayer. Se retiró el panel Today's Plan | Agenda usa los registros de planificación compartidos. El resumen de Inicio es una vista | Mostrar la siguiente reserva y el tiempo libre sin repetir la lista del día |
| Habits | Metas variables, eventos en fechas concretas y registro de avances | Consulta de hábitos y registros sincronizados | Calcular en PC lo que falta con las mismas reglas de Android |
| Focus | Temporizador y vínculo con hábitos | Consulta de sesiones sincronizadas | Iniciar y continuar desde cualquiera de los dos equipos con una sola sesión activa |
| Objetivos y planes | Jerarquías y periodos con progreso basado en actividades | No se encontró la colección de objetivos en la sincronización compartida | Sincronizar objetivos y relaciones antes de construir el editor web |

La existencia de una colección sincronizable no demuestra que la cuenta haya terminado de subir sus datos. Para validar el circuito real se necesita comprobar el último reporte, completar el envío y verificar el mismo identificador en los dos equipos.

## Ejemplo de un día

1. En el móvil, guardar Presentación con entrega el viernes y pasos Guion, Diapositivas y Ensayo. Capturar Lección 3 con los pasos Ver vídeo y Resolver ejercicios.
2. Desde el PC, elegir Guion (35 min) y Ver vídeo (25 min). Añadir una cita de 11:00 a 12:00 y reservar 09:00–09:35 y 14:00–14:25 para los dos pasos. Si quedan 15 min de lectura, la carga prevista de actividades es de 75 min. Los bloques ya cubren 60 de esos minutos.
3. En Android, abrir Focus durante 25 min para el guion. Si faltan 10 min, dejar el paso abierto y elegirlo para mañana con esa estimación. Completar Ver vídeo sin cerrar la lección. La entrega sigue siendo el viernes.
4. Al consultar la disponibilidad, revisar también los compromisos externos de Google. Hasta integrar la consulta, los huecos de TrackMaster solo descuentan su calendario propio.

## Paridad por etapas

| Etapa | Resultado verificable |
| --- | --- |
| Agenda y calendario | Elegir una microtarea existente desde el PC, reservarle dos bloques y mover uno en Android sin cambiar la entrega. |
| Lista maestra editable | Crear y dividir tareas en ambos equipos, editar área, prioridad, esfuerzo y fecha, completar y archivar. Verificar reintentos y conflictos con el teléfono desconectado. |
| Hábitos, Focus y objetivos | Compartir metas dinámicas, excepciones, historial y orden. Asociar una sesión a una actividad y evitar dos temporizadores simultáneos. Medir objetivos con el mismo criterio en ambos equipos. |
| Diario, ánimo, estadísticas y finanzas | Editar plantillas y entradas, vincular hábitos una sola vez, consultar informes y gestionar movimientos, presupuestos y planes con validaciones compartidas. |
| Archivos, ajustes y respaldos | Decidir qué adjuntos transferir, comprobar restauraciones y definir equivalentes de escritorio para alarmas, notificaciones y accesos rápidos. |

## Datos y reglas

| Registro | Datos principales |
| --- | --- |
| Actividad | Identificador global estable, título, proyecto o actividad superior, área, entrega opcional, prioridad, esfuerzo en minutos y estado. |
| Selección diaria | Fecha local, identificador de actividad y orden. Una actividad aparece una vez por fecha. Conserva el historial del plan. |
| Reserva | Identificador, actividad, inicio, fin y zona horaria. Una actividad admite varias reservas. |
| Compromiso | Título, inicio, fin, zona horaria y calendario personal. Puede existir sin actividad. |
| Sesión de Focus | Identificador de actividad y tiempo efectivo. La finalización de la sesión registra tiempo y deja disponible la acción de completar. |

Mover o eliminar una reserva solo afecta el horario. Si pasa a otro día, ofrecer mover también la selección. Cambiar la entrega no cambia la reserva. Completar conserva la historia y ofrece liberar las reservas futuras. Calcular la disponibilidad en la jornada elegida por el usuario, descontando la unión de los intervalos ocupados. Mostrar el esfuerzo sin reservar y el tiempo pendiente de hábitos por separado para evitar contar dos veces un bloque.

## Paso de los datos actuales

- Reutilizar Tasks y sus títulos, fechas, horas, estado y pasos. Mantener fecha y hora existentes durante la migración sin crear reservas ni asignar automáticamente a Hoy. Tratar la fecha existente como entrega al presentar la nueva separación.
- Dar un identificador global estable a las tareas y pasos al migrarlos. Conservar un vínculo entre el identificador global y el ID local que usan objetivos existentes. Migrar los pasos una sola vez y mantener orden y cumplimiento.
- Mantener Room disponible en Android sin conexión. Probar primero un canal de escritura autenticado y validado para planificación, independiente de la proyección de consulta y su clave privada. Limitar sus reglas a los documentos del propietario y los campos admitidos.
- Enviar cambios con un identificador de operación y revisión de origen. Repetir sin duplicar. Si cambia el mismo campo desde dos pantallas, conservar la edición pendiente y ofrecer resolver el conflicto. Probar una restauración sin que la copia de consulta anterior sobrescriba el plan.

## Pruebas de aceptación del sistema completo

1. Crear, editar y completar una microtarea en web y Android. Verificar convergencia, operación repetida, edición simultánea, desconexión y restauración. Mantener acceso a las tareas actuales durante la migración.
2. Construir la tabla de Lista maestra y la pantalla Hoy. Seleccionar explícitamente, ordenar, ver carga, y decidir qué hacer con pendientes al cierre. Mostrar hábitos en una sección separada, aplicando la meta vigente y las excepciones.
3. Crear y editar citas puntuales y reservas en la cuadrícula semanal de PC y la vista diaria de Android. Abrir Focus desde la microtarea. Validar el flujo completo en ambos dispositivos.
4. Evaluar series recurrentes, calendarios externos de consulta y edición de objetivos en PC cuando se use la versión inicial.

## Primera prueba de uso

### Presentación, curso y cita

1. En el celular, capturar «Presentación del viernes» y añadir los pasos «Esquema», «Diapositivas» y «Ensayo». Marcar el viernes como fecha de entrega. Crear «Lección 4» como otra tarea. Esperar a que el PC reciba ambas.
2. En Agenda del PC, elegir «Esquema» para el martes con 35 minutos y «Lección 4» con 25. El total elegido es 60 minutos. Si siguen pendientes 15 minutos de lectura, reservar capacidad para 75 minutos de trabajo personal. El cálculo del PC incluye en esta etapa solo la selección de tareas.
3. En el calendario propio, crear una cita de 11:00 a 12:00, reservar el esquema de 09:00 a 09:35 y la lección de 14:00 a 14:25. Comprobar que cambiar la cita deja intacta la entrega. El indicador de huecos solo conoce los compromisos cargados en TrackMaster.
4. En el celular abrir Focus desde Agenda. Tras 25 minutos de trabajo en el esquema, conservarlo pendiente si falta una parte. Ajustar la estimación restante a 10 minutos. Al cerrar el día, elegirlo para mañana o dejarlo en la lista. La reserva anterior conserva el horario previsto.

### Decisión sobre Google Calendar

| Modalidad | Dónde editar | Beneficio y esfuerzo |
| --- | --- | --- |
| En paralelo | Google para compromisos externos y TrackMaster para la planificación personal. | Permite empezar de inmediato. Hay que comprobar manualmente los cruces con compromisos externos. |
| Consulta | Google para reuniones externas. Mostrar en TrackMaster la disponibilidad o las citas y abrir su enlace. | Esfuerzo medio. Permite calcular huecos con calendarios compartidos. |
| Reservas vinculadas | TrackMaster para tareas, Google y TrackMaster para la hora de las reservas vinculadas. | Esfuerzo alto. Requiere autorización, identificadores de calendario y evento, resolución de conflictos y actualización incremental. |

Al mover en Google una reserva vinculada, cambiar su horario y ofrecer mover la selección si cambia de día. Al borrarla, liberar el tiempo. Al completar la microtarea, ofrecer liberar las reservas futuras. Al reprogramar la entrega, mostrar los bloques afectados y permitir conservarlos o moverlos.

### Criterios para las siguientes etapas

En PC, la tabla muestra actividad, área, proyecto, fecha de entrega, prioridad y esfuerzo. Las filas de proyecto se expanden para mostrar sus microtareas. Los filtros de horizonte son Esta semana, Este mes, Más adelante y Sin fecha. La prioridad es manual y la urgencia se calcula a partir de la fecha de entrega.

En Android, crear una microtarea desde Tasks y elegirla para Hoy debe ser posible en pocos pasos. En PC, confirmar que aparece con el orden elegido. Reservarla desde la vista semanal y comprobar que el bloque aparece en el día del móvil. Cambiar la hora en Android, registrar una sesión parcial y confirmar en PC que se conservan la entrega y el estado pendiente. Completar después y verificar que el bloque pasado sigue disponible en el historial.

El progreso de la sincronización actual se reporta por separado de la publicación de los datos. La fecha del último reporte indica la antigüedad del contador, especialmente cuando Android está cerrado o Firebase no recibe los envíos.
