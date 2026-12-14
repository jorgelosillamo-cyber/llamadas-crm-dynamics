# Llamadas CRM

App Android que lee el registro de llamadas, las cruza con un Excel de contactos
exportado de Microsoft Dynamics 365 y genera un Excel de actividades
"Llamada de teléfono" listo para importar en Dynamics.

## Uso

1. En Dynamics, abre la vista de contactos › **Exportar a Excel** y pasa el archivo al móvil.
2. En la app: **Importar Excel de contactos**. Detecta solas las columnas de teléfono
   (Teléfono del trabajo, Teléfono móvil…) y el nombre.
3. Elige desde qué fecha y qué tipos de llamada (salientes, entrantes, perdidas).
4. Opcional: en WhatsApp, abre un chat › Más › **Exportar chat** › Sin archivos y
   compártelo con *Llamadas CRM*. Se crea una actividad por día de conversación.
5. **Generar Excel de actividades** y súbelo en Dynamics: Configuración ›
   Administración de datos › Importaciones › Importar datos, tipo de registro *Llamada de teléfono*.

Los números se comparan sin espacios ni prefijo +34/0034.

## Columnas del Excel

Asunto · Número de teléfono · Dirección · Referente a · Duración · Inicio real ·
Fin real · Fecha de vencimiento · Estado de la actividad · Descripción

## Compilar

El APK lo compila GitHub Actions en cada push (pestaña *Actions* › artefacto
`LlamadasCRM-apk`). En local: `./gradlew :app:assembleRelease` con Android SDK.
Los tests de la lógica (`core/`) se ejecutan con `./gradlew :core:test`.
