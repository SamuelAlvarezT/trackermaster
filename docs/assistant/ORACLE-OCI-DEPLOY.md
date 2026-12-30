# Despliegue de TrackMaster en Oracle Cloud Always Free

Estado: preparado localmente. Antes de crear nada, comprobar si ya existe una VM en Compute > Instances, en la región principal y compartimento correspondiente. La instalación requiere acceso a OCI y capacidad gratuita disponible.

## 1. Validar primero el agente actual

En el mismo Windows que ejecutó `Configurar-agente.cmd`, abre `Validar-agente.cmd`. Confirma únicamente una clave de Google AI Studio perteneciente al proyecto gratuito de TrackMaster y escribe la clave en la entrada oculta si se solicita. El programa autentica al agente dedicado, verifica el catálogo remoto y realiza hasta cinco solicitudes con un caso semanal ficticio; respeta el presupuesto local del agente (seis solicitudes al día en la configuración actual). Los resultados quedan en `web/agent-state/live-validation.json`. No se publican informes del caso ficticio ni se modifican metas.

## 2. Crear la VM gratuita

1. Inicia sesión en https://cloud.oracle.com/ y utiliza la región principal de la cuenta.
2. Abre Compute > Instances > Create instance. Usa `trackmaster-agent` como nombre.
3. Selecciona una imagen Ubuntu Always Free compatible con ARM y `VM.Standard.A1.Flex` con 1 OCPU y 6 GB de RAM como configuración inicial. Verifica el saldo gratuito de tu tenancy y que la consola confirme la elegibilidad Always Free. No actives Pay As You Go ni servicios de prueba facturables. Si no hay disponibilidad, espera; no elijas una alternativa de pago.
4. El volumen de arranque predeterminado debe mantenerse dentro de la asignación gratuita total de 200 GB. No agregues balanceadores ni volúmenes adicionales para esta fase.
5. Configura una clave pública SSH propia y permite el acceso SSH únicamente desde la red administrativa autorizada. No abras puertos HTTP ni del modelo. Comprueba la huella del servidor por un canal confiable antes de aceptar su clave SSH.
6. Conéctate a la VM y verifica `uname -m`, capacidad de disco y estado de la red. El instalador incorpora `bootstrap-node.sh`: en Ubuntu sin Node/npm preexistentes, descarga Node 24.24.0 LTS desde https://nodejs.org/en/download y comprueba el SHA-256 oficial correspondiente a ARM64 o x64 antes de instalarlo. Si hay una versión preexistente incompatible, se detiene sin sobrescribirla.

## 3. Instalar el agente con credenciales protegidas

Desde PowerShell en la raíz del proyecto, con el mismo usuario de Windows que protegió las credenciales:

```powershell
powershell.exe -NoProfile -File .\web\deploy\deploy-oci.ps1 -Target ubuntu@IP_DE_LA_VM -KeyFile C:\ruta\clave_ssh_privada
```

El script exige un host SSH previamente verificado, Ubuntu y ausencia de instalación previa. Verifica SHA-256, instala Node 24 y dependencias y transmite solo la identidad dedicada de Firebase por SSH, tras autorización. No transfiere clave Gemini ni un presupuesto habilitado: dailyLimit=0, compare, memory y analyst desactivados. Credenciales Linux root 0600 mediante systemd LoadCredential. Si falla, inspeccionar antes de repetir; no eliminar una instalación parcial automáticamente.

## 4. Comprobar el despliegue

Dentro de la VM:

```bash
sudo systemctl status trackmaster-health.service --no-pager
sudo journalctl -u trackmaster-health.service -n 20 --no-pager
sudo systemctl is-enabled trackmaster.timer
```

El chequeo manual debe terminar con `Result=success` y `ExecMainStatus=0`. Verifica que la identidad Firebase sea la dedicada y que Android haya sincronizado el dataset recientemente. El temporizador de análisis personal **permanece deshabilitado** hasta autorización explícita y una revisión de privacidad. El agente de beneficios ya configurado en Windows debe seguir funcionando; no se elimina ni sustituye en este paso.

Antes de habilitar trackmaster.timer, preservar el contador y las reservas por fecha al migrar. Desactivar únicamente el programador Windows de los informes personales, esperar cualquier ejecución en curso y verificar el traspaso. La transferencia de Gemini y activación del temporizador requieren autorización posterior. No desactivar el catálogo estudiantil ni activar memoria o Antigravity en esta etapa.

## 5. Límites y recuperación

- Comprueba los límites reales de cada modelo en AI Studio y no aumentes el presupuesto después de un HTTP 429. El contador local no sustituye el contador global de Google, especialmente mientras Android y Windows comparten un proyecto API.
- Oracle puede recuperar instancias gratuitas inactivas. Mantén una copia del paquete y la configuración recuperable en Windows; no generes actividad artificial para impedir la recuperación.
- Documentación oficial: https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm
