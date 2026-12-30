# GitHub Education y TrackMaster — ruta de desarrollo y publicación

Revisión: 24 de diciembre de 2026. Estado: repositorio privado creado y primera validación CI aprobada. Sin credenciales transferidas ni conexión a Firebase desde GitHub.

## Validación de GitHub Actions — 24/12/2026

- Repositorio privado: https://github.com/SamuelAlvarezT/trackmaster-catalog (rama `main`, seis archivos del paquete mínimo).
- GitHub Pro académico comprobado a USD 0; cupo de cómputo incluido USD 18 y presupuesto de Actions USD 0 para bloquear gastos adicionales. Beneficios académicos vigentes hasta el 11/11/2028.
- Variable no sensible `TRACKMASTER_ZERO_COST_CONFIRMED=YES`. Sin secretos de Firebase o Gemini configurados.
- Primera ejecución manual: [run #1 / job cloud](https://github.com/SamuelAlvarezT/trackmaster-catalog/actions/runs/51674272407/job/159733970790), operación `test`, resultado Success, 5 pruebas aprobadas, 0 fallos. No se ejecutó la publicación real ni se cambió Firebase.
- Pendiente antes de cualquier prueba real: validar las reglas propuestas en un emulador, autorizar su publicación y crear una identidad exclusiva de catálogo. No reutilizar el agente de informes personales.

## Qué aporta el Pack

- GitHub Pro gratuito mientras se mantenga la elegibilidad. Su cuota incluida de Actions es actualmente de USD 18 de cómputo al mes (equivalente a unos 3.000 minutos en un runner Linux estándar a USD 0,006/min), compartida con otros usos. No es saldo transferible a Firebase ni Gemini.
- Codespaces: 180 horas-núcleo y 20 GB-mes con Pro. Una máquina de dos núcleos consume dos horas-núcleo por hora activa. Es un entorno de desarrollo, no un servidor permanente.
- Copilot Student: autocompletado y cuota de IA. Útil para programar y probar Kotlin y React, no sustituye una clave independiente de Gemini API.
- Azure for Students: USD 100 de crédito, sujeto a elegibilidad. Es una alternativa para el agente programado en Linux; no migrar Firebase, ni activar recursos facturables, hasta verificar el plan y los límites.

GitHub Actions se reserva para probar y publicar versiones del software y del catálogo. No se utilizará como servidor permanente, ni para ejecutar análisis personales, investigación mensual externa o consultas automáticas a Gemini. La automatización e investigación existentes en Windows continúan sin cambios.

## Paquete mínimo

Desde la raíz:

```powershell
node --test web/deploy/cloud-job.test.mjs
node web/deploy/package-cloud.mjs
```

El resultado queda en `web/agent-state/trackmaster-cloud.tar.gz` y contiene exclusivamente seis archivos permitidos: package.json, package-lock.json, script y pruebas del publicador, catálogo público y workflow manual. Extraerlos en un repositorio privado dedicado, no subir el proyecto completo. El workflow está deshabilitado hasta confirmar la cuota sin gastos y no tiene cron automático.

## Antes de conectar Firebase real

### Resultado de validacion local - 24/12/2026 (Colombia)

- El propietario ejecuto `Validar-Reglas-TrackMaster.cmd` y compartio la salida completa: 2 archivos de pruebas correctos, 19/19 pruebas aprobadas (10 del asistente y 9 de Firestore), codigo de salida 0 y emulador detenido normalmente. Los mensajes `PERMISSION_DENIED` corresponden a intentos de acceso rechazados por diseno.
- Huella SHA-256 de las reglas locales comprobada despues de recibir el resultado: `288793D6E7859184C291EAFB3AF8BDB2A9499DF12F72351FBD15E64A7F2A0EA7`. No se ha publicado este archivo en produccion.
- Siguiente paso: autorizacion explicita para comparar las reglas activas de produccion con el candidato validado y publicar exclusivamente las reglas, si no se eliminaran cambios existentes. No crear credenciales ni modificar documentos de autorizacion hasta comprobar la publicacion.

### Publicacion limitada autorizada

**Publicacion completada y verificada (24/12/2026, hora Colombia).** La salida de PowerShell confirma que la base activa coincidia, la compilacion remota fue correcta y se publico exclusivamente el candidato. El recibo local `web/agent-state/rules-validation/publication.json` contiene los identificadores de ambas versiones y la huella del candidato, comprobada nuevamente contra `firestore.rules`. La copia de las reglas anteriores tiene la huella `9025157DECE43BB56E4C9CEC29770F88217A085D7B349E87644C300484894F6E`. No se modificaron documentos, usuarios, hosting ni indices. El publicador exclusivo aun no tiene identidad ni credenciales autorizadas.

### Alta exclusiva de catalogo autorizada

**Alta y prueba cloud completadas (24/12/2026, Colombia).** La sesion local del propietario creo la nueva identidad, verifico `privateCloud/catalogAgent` y configuro exclusivamente los dos secretos de GitHub Actions. Se conserva la recuperacion cifrada mediante DPAPI; el recibo `web/agent-state/catalog-onboarding/receipt.json` no contiene credenciales. Se ejecuto manualmente [run #2 / health](https://github.com/SamuelAlvarezT/trackmaster-catalog/actions/runs/51712544090/job/159859882581) en `main`, 11 segundos, resultado Success. Salida verificada: `{"connected":true,"fresh":true,"catalogMatches":true,"published":false,"status":"ok"}`. No se publico nada porque el catalogo remoto ya coincide con el versionado. No se ha activado cron de Actions ni se ha sustituido la automatizacion Windows. Una futura publicacion de catalogo modificado se realizara mediante la operacion manual `benefits` previamente autorizada.

### Reintentos locales con privilegio minimo

**Validacion local completada (24/12/2026, Colombia).** El propietario ejecuto `Validar-Catalogo-Local.cmd`: `connected=true`, `fresh=true`, `catalogMatches=true`, `published=false`, `status=ok`. Se verifico el archivo `local-health.json` y su huella frente a las credenciales DPAPI actuales; la activacion es correcta. Los siguientes reintentos de `entregar-beneficios.mjs` seleccionaran el publicador exclusivo. No se ha comprobado una ejecucion programada posterior ni se ha modificado su horario.

Se preparo `Validar-Catalogo-Local.cmd` para probar `health` con la identidad exclusiva, descifrando DPAPI solo en memoria de la sesion Windows del propietario. Solo una verificacion exitosa escribe el marcador `local-health.json`, ligado a la huella de las credenciales cifradas. A partir de ese momento `entregar-beneficios.mjs` usa el mismo publicador que GitHub y no recurre al agente personal si falla. Comprueba el dataset activo incluso si el archivo no cambio, protege catalogos posteriores y requiere sincronizacion reciente antes de escribir. Se conserva la tarea Windows existente, sin añadir otra ni modificar su horario. Pruebas locales: 8/8 (5 cloud y 3 de integracion local); 25 beneficios y ambas copias coinciden. Pendiente ejecutar `Validar-Catalogo-Local.cmd` desde la sesion autorizada. No se cambio el contenido del catalogo ni se despliegan reglas adicionales.

`Configurar-Catalogo-GitHub.cmd` prepara el alta interactiva desde la sesion Windows del propietario, ya autorizada: comprueba el repositorio privado, sus seis archivos exactos, el permiso administrativo, la confirmacion de costo cero y las reglas publicadas. Solicita un correo o alias exclusivo bajo control del propietario, genera una contrasena aleatoria, cifra la recuperacion con DPAPI de Windows, crea una identidad sin reutilizar ninguna existente y crea solo `privateCloud/catalogAgent` si no existe. Comprueba los UID de `owner` y `agent` con mascara de campos, sin recuperar la clave de escritura ni datos personales. Los dos valores de GitHub Actions se envian por entrada estandar a `gh secret set`, no como argumentos ni texto en disco; se comprueban los nombres de secretos y se detiene ante cualquier configuracion ajena. 7 comprobaciones locales aprobadas; aun pendiente ejecutar desde la sesion autorizada. No ejecuta el workflow ni publica el catalogo. Verificacion real de credenciales: posterior ejecucion `health` de solo lectura.

El propietario autorizo la actualizacion de reglas tras comparar produccion. `Publicar-Reglas-TrackMaster.cmd` usa la sesion local de Firebase CLI y exclusivamente el proyecto `trackmaster-a3212`, base `(default)`. Verifica las huellas del candidato probado y de la base Git, conserva una copia de las reglas remotas (solo codigo) en `web/agent-state/rules-validation/`, compila el candidato, comprueba que la version activa no haya cambiado y publica solo si la base de produccion coincide. Verifica despues el identificador de la version y el contenido de las reglas publicadas. Si hay diferencias no esperadas, no publica. La CLI con credenciales esta bloqueada desde el entorno del asistente; pendiente ejecutar desde la sesion del propietario. Autoprueba local del comparador: 5 comprobaciones aprobadas, sin acceso a Firebase. No se autoriza crear usuarios o credenciales por esta publicacion.

Prueba local aislada: ejecutar `Validar-Reglas-TrackMaster.cmd` desde PowerShell. Utiliza únicamente el proyecto ficticio `demo-trackmaster`, las dependencias locales y el emulador de Firestore en el puerto 8285; no despliega reglas ni lee datos reales. Además de las pruebas anteriores, revisa el cambio de dataset activo, la exclusión de la identidad de informes y la vinculación al propietario verdadero. No basta con validar el publicador en CI: el emulador debe aprobar todas las pruebas de seguridad antes del despliegue.

La identidad existente `privateCloud/agent` dispone de acceso a métricas personales. No utilizarla en GitHub; tampoco reutilizar su contraseña protegida con DPAPI. Los cambios locales de `firestore.rules` proponen una identidad nueva y estrictamente limitada a leer la metadata de sincronización y leer/publicar `student-benefits` del dataset activo. No puede consultar listas, hábitos, gastos, propuestas u otros informes. Se conservan los permisos y el comportamiento de los agentes actuales.

1. Verificar las pruebas de reglas en el emulador, revisar el cambio y obtener autorización explícita antes de desplegarlo. No modificar `privateCloud/owner` ni `privateCloud/agent`.
2. Crear una cuenta Firebase Authentication exclusiva del catálogo, con UID diferente del propietario y del agente de informes. Una vez revisadas y publicadas las reglas, crear `privateCloud/catalogAgent` con strings `uid` (nuevo UID) y `ownerUid` (propietario actual). No sobrescribir si existe y tiene otro valor.
3. En GitHub, comprobar que el repositorio es privado y establecer un presupuesto bloqueante de cero gastos adicionales para Actions. No añadir métodos de pago ni activar productos de pago.
4. En Settings > Secrets and variables > Actions, definir la variable `TRACKMASTER_ZERO_COST_CONFIRMED=YES` solo tras verificar el presupuesto. Para acceso real, configurar dos secretos por un canal seguro directamente en GitHub; jamás en el repositorio, terminal compartida o conversación:
   - `TRACKMASTER_CONFIG_JSON`: JSON con `ownerUid`, `catalogAgentUid` y `firebase` (apiKey, authDomain, projectId, appId). No incluir `agentUid`, credenciales personales ni Gemini.
   - `TRACKMASTER_FIREBASE_CATALOG_JSON`: JSON con `email` y `password` exclusivos de la nueva cuenta.
5. En Actions, ejecutar manualmente `test` (valor inicial; sin secretos ni Firebase), después `health` (solo lectura) y finalmente `benefits` si se autoriza publicar el catálogo versionado. Verificar en Android/web, sin sustituir el programador Windows. No publica cuando la sincronización está vencida y no sobrescribe catálogos de fecha posterior. Los logs devuelven únicamente estado, no identificadores ni contenido.

## Fuentes oficiales

- https://education.github.com/pack
- https://docs.github.com/en/billing/concepts/product-billing/github-actions
- https://docs.github.com/en/billing/concepts/product-billing/github-codespaces
- https://docs.github.com/en/site-policy/github-terms/github-terms-for-additional-products-and-features
- https://docs.github.com/en/actions/how-tos/troubleshoot-workflows
