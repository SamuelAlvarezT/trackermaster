# TrackMaster en Google Play

## Estado de la versión privada

El Samsung usa com.trackermaster.app con firma de depuración, SDK objetivo 35 y sincronización para un propietario. Conservar esa instalación y su copia de respaldo. El nombre del paquete público debe decidirse antes del primer envío. Recomiendo un identificador independiente para probar ambas instalaciones y verificar la importación del respaldo sin eliminar la privada.

## Preparación para el primer envío

1. Comprobar si ya existe una cuenta de desarrollador. El [registro de Play Console](https://support.google.com/googleplay/android-developer/answer/6112435) cuesta 25 USD una vez. Completar verificación del titular y configurar el perfil de pagos antes de vender.
2. Migrar a [API 36 o superior](https://support.google.com/googleplay/android-developer/answer/11926878), probar en Android 16 y en el Samsung. Comprobar alarmas, inicio tras desbloquear, notificaciones, teclado, tablet y restauración. Revisar la necesidad de superposición, alarmas exactas y servicio especial en primer plano.
3. Generar un Android App Bundle de release con clave de carga protegida y Play App Signing. Inspeccionar los recursos finales. La configuración privada solo corresponde a debug. Para ofrecer sincronización pública, crear un entorno independiente con aislamiento por usuario y probar que dos cuentas no puedan leer ni modificar datos ajenos. No distribuir el APK personal.
4. Preparar ficha con icono, capturas de datos ficticios, clasificación, correo de soporte y acceso de revisión. Texto breve propuesto para una versión local — Organiza tareas y hábitos, registra tus sesiones de enfoque y revisa tu día.
5. Documentar el tratamiento real de diario, ánimo, finanzas, fotos, tareas, compras e identificadores. Publicar la [política de privacidad](https://support.google.com/googleplay/android-developer/answer/10144311) y completar Seguridad de los datos. Si se crean cuentas, incluir solicitud de eliminación dentro y fuera de la app.
6. Probar internamente antes de una prueba cerrada. Para las [cuentas personales nuevas sujetas al requisito](https://support.google.com/googleplay/android-developer/answer/14151465), mantener al menos 12 participantes inscritos durante 14 días consecutivos y solicitar acceso a producción.

## Producto digital propuesto

Piloto de compra única no consumible de un paquete de plantillas extra para Journal, con identificador provisional journal_templates_plus. Mantener las funciones actuales para el propietario. Precio, catálogo y disponibilidad quedan por decidir. Mostrar el precio localizado que devuelve Play antes de confirmar.

- Integrar [Play Billing](https://developer.android.com/google/play/billing/integrate) y verificar en el servidor el token, paquete, producto, comprador y estado. Conceder el acceso una sola vez tras confirmar PURCHASED. Confirmar la entrega a Play, reintentar fallos y retirar el acceso ante revocación sin borrar entradas creadas.
- Comprobar compras al recuperar la conexión y al reinstalar. Probar cancelación, pago pendiente, rechazo, duplicado, cambio de cuenta, reembolso y restauración con [cuentas de licencia y medios de prueba](https://developer.android.com/google/play/billing/test/setup). Verificar que el medio indique prueba antes de continuar.
- El [saldo de Google Play](https://support.google.com/googleplay/answer/3423011?hl=es-co) está sujeto a restricciones de uso y transferencia. No contar con él para financiar el alta ni convertirlo en ingresos mediante compras propias.
