# NexCRM Bridge (Ibernex)

App Android que lee el registro de llamadas, las cruza con un Excel de contactos
exportado de Microsoft Dynamics 365 y genera un Excel de actividades
"Llamada de teléfono" listo para importar en Dynamics.

## Uso

1. En Dynamics, abre la vista de contactos › **Exportar a Excel** y pasa el archivo al móvil.
2. En la app: **Importar Excel de contactos**. Detecta solas las columnas de teléfono
   (Teléfono del trabajo, Teléfono móvil…) y el nombre.
3. Elige desde qué fecha y qué tipos de llamada (salientes, entrantes, perdidas).
4. Opcional: en WhatsApp, abre un chat › Más › **Exportar chat** › Sin archivos y
   compártelo con *NexCRM Bridge*. Se crea una actividad por día de conversación.
   Se pueden elegir o compartir hasta 30 chats de golpe.
5. **Generar Excel de actividades** y súbelo en Dynamics: Configuración ›
   Administración de datos › Importaciones › Importar datos, tipo de registro *Llamada de teléfono*.

6. **Comparar con la agenda y actualizar**: coteja los contactos del CRM con los del
   teléfono (por número y correo). El CRM manda: se corrigen nombre, empresa y cargo,
   y se añaden los teléfonos y correos que falten. Los contactos del CRM que no estén
   en el teléfono se pueden crear (desmarcados por defecto). No se borra nada y antes
   se guarda una copia `.vcf` de los contactos modificados.

7. **Resumen por voz al colgar**: actívalo y, al terminar una llamada con un contacto o
   cliente del CRM, se abre una pantalla para dictar el resumen (o llega una notificación
   si no se da el permiso «Mostrar sobre otras apps»). El texto va a la *Descripción*.

También se puede importar el Excel de **Clientes** (empresas) para reconocer sus teléfonos:
la llamada sale con la empresa en *Llamada a* y *Referente a*.

Los números se comparan sin espacios ni prefijo +34/0034. Si un número lo comparten
varios contactos del CRM (centralita), ese contacto del teléfono no se toca.

## Columnas del Excel

Las mismas que la vista "Mis llamadas de teléfono" exportada de Dynamics:
(No modificar) ×3 (vacías, para crear registros nuevos) · Llamada a · Número de teléfono ·
Asunto · Referente a (el Cliente del contacto) · Prioridad · Fecha vencimiento · Autor ·
Comienzo real · Descripción · Fecha de inicio · Tipo de actividad · Duración (minutos).

## Compilar

El APK lo compila GitHub Actions en cada push (pestaña *Actions* › artefacto
`NexCRM-Bridge-apk`). En local: `./gradlew :app:assembleRelease` con Android SDK.
Los tests de la lógica (`core/`) se ejecutan con `./gradlew :core:test`.
