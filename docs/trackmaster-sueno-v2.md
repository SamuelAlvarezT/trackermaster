# TrackMaster: motor de sueño v2 y hoja de ruta

Este cambio conserva el formato antiguo de las estimaciones y las identifica como registros heredados; no borra el historial. Las nuevas estimaciones guardan origen e interrupciones. El acceso de uso existente se mantiene como método de respaldo. Los segmentos de Google son opcionales y requieren consentimiento de actividad física. No se almacenan lecturas crudas de sensores ni se añaden permisos de ubicación o micrófono para esta función.

## Validación

- Las siete pruebas de `SleepHistoryTest` pasaron con Play Services Location 21.3.0, compatible con la versión de Kotlin del proyecto.
- Se compiló una APK con la corrección de sueño y se actualizó en el Samsung A33. Se verificaron la firma y el contenido de la APK instalada, la apertura de TrackMaster y la conservación de las ocho fechas de sueño existentes.
- Se concedió el permiso de actividad física en el Samsung y la tarjeta de Inicio confirmó «Detección por sensores activada».
- En la revisión del 28 de diciembre, realizada después de instalar la APK esa mañana, el registro de la noche anterior todavía mostraba el origen `PHONE`. Se confirmó en la tarjeta y en el registro persistido. Queda por observar una noche posterior a la activación de Google Sleep.

## Pruebas pendientes en el dispositivo

- Observar una noche completa con los sensores activos. Comprobar reinicio, revocación y desactivación.
- Comparar la estimación del teléfono con la hora comunicada por el usuario; verificar interrupciones breves y despertares tardíos. El respaldo sigue siendo una inferencia de inactividad, no una medición fisiológica.
- Confirmar que el historial antiguo y los demás módulos permanecen intactos. Las correcciones manuales no se sobrescriben. La tarjeta permite corregir la noche de hoy; edición de fechas anteriores pendiente.
- Quedan pendientes la edición de siestas independientes y la validación de confianza del motor. Las sesiones separadas que importa Health Connect sí aparecen por separado.

## Sueño en TrackMaster PC

En Android 14 o posterior, Health Connect permite importar las sesiones disponibles al autorizar la lectura de sueño en Contexto digital. En los solapamientos, tiene prioridad la corrección manual, seguida de Health Connect, Google y la estimación por teléfono. Las sesiones que no se solapan se conservan por separado en Estadísticas → Sueño.

El interruptor **Sincronizar sueño con TrackMaster PC** en Inicio comparte horarios, duración y origen con la cuenta propietaria. En PC aparecen en **Contexto digital → Sueño de Android**. Hace falta que las reglas del proyecto Firebase incluyan `sleep_days`. Al apagar el interruptor se detienen los próximos envíos. Los registros previamente enviados siguen visibles en PC.

La regla `sleep_days` está publicada en el proyecto de TrackMaster. Las 20 pruebas del emulador pasaron, incluida la lectura con la cuenta propietaria y la escritura desde Android para el conjunto de datos activo.

El 30 de diciembre se comprobó la APK instalada en el Samsung A33 y se verificaron diez fechas de sueño disponibles para PC en el conjunto de datos activo de Firebase. La tarjeta de Inicio también mostró una noche con origen de sensores de Google. Health Connect devolvió cero sesiones disponibles con el permiso concedido.

## Bienestar digital

En Android, activa **Guardar historial de uso** en Contexto digital después de conceder el acceso de uso. El historial local conserva hasta 90 días desde que puede observarlos, muestra el tiempo por app y registra los desbloqueos disponibles desde Android 9. La hora previa al sueño usa el inicio de la sesión principal, si hay datos de uso para cubrir ese intervalo.

La clasificación se aplica al historial al consultarlo. Focus usa los intervalos activos observados desde que se habilita el historial. El informe de los últimos siete días cerrados compara con la semana anterior cuando hay al menos cuatro días coincidentes por semana con sueño, hábitos y uso. El cálculo del informe se hace en Android, sin Gemini.

En el Samsung se comprobó la vista diaria de uso, desbloqueos y hora anterior al sueño, junto con el informe semanal en estado de cobertura insuficiente. Pasaron diez pruebas de Android de consolidación del sueño y medición de uso.
