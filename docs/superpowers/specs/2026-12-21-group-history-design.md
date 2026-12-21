# Historial local de grupos

## Contexto

JumpVoice hoy guarda un único grupo actual en `SettingsStore` (`invite_encrypted`,
`group_id` y `group_name`). Crear un grupo nuevo o unirse a otro reemplaza esos
valores, y “Salir del grupo” los borra. No hay forma de volver a un grupo que la
persona ya creó o al que ya se unió sin escanear o pegar de nuevo la invitación.

## Objetivo

Mantener un historial local y gestionable de los grupos creados o unidos, para
que la persona pueda volver a uno con un toque, ver cuál es el grupo actual y
quitar entradas que ya no usa.

## Fuera de alcance

- Sincronización en la nube o historial compartido entre dispositivos.
- Cambiar el formato de los códigos de invitación (`jv1...`) o el protocolo de
  sesión.
- Cambiar el comportamiento de los disparadores Bluetooth más allá de seguir
  usando el grupo actual guardado.
- Editar el nombre de un grupo del historial o fusionar grupos.

## Persistencia

### Claves actuales

Se mantienen las claves actuales del grupo activo para no romper sesiones,
triggers Bluetooth ni instalaciones existentes:

- `invite_encrypted`
- `group_id`
- `group_name`

### Historial

Se añade una clave `group_history` en el mismo DataStore de
`jumpvoice_settings`, con una lista JSON de entradas:

```json
[
  {
    "groupId": "b37a...",
    "inviteCodeEncrypted": "...",
    "groupName": "Ruta Norte",
    "lastUsedAt": 1797826681000
  }
]
```

- Cada `inviteCodeEncrypted` se cifra individualmente con `GroupCipher`, igual
  que el código del grupo actual. Nunca se guarda un código de invitación en
  texto plano.
- `lastUsedAt` es un timestamp en milisegundos que ordena el historial de más
  reciente a más antiguo.
- La identidad de una entrada es `groupId`. Crear, unirse o volver a un grupo
  existente actualiza su nombre, invite cifrado y `lastUsedAt` en lugar de
  duplicarlo.
- El historial no tiene límite automático de cantidad; la persona puede quitar
  entradas manualmente.

### Operaciones

- **Crear grupo:** guarda el grupo actual como hoy y además hace upsert de la
  entrada en el historial con el nombre elegido.
- **Unirse a un grupo:** valida y guarda el grupo actual como hoy y además hace
  upsert en el historial.
- **Volver a un grupo del historial:** descifra su invite, lo copia a las claves
  actuales y actualiza su `lastUsedAt`/posición. No modifica el grupo actual si
  la operación falla.
- **Salir del grupo:** limpia las claves del grupo actual, pero conserva la
  entrada en el historial.
- **Quitar del historial:** elimina la entrada. Si coincide con el grupo actual,
  también limpia el grupo actual.
- **Migración:** si al cargar el historial no existe la clave o está vacía y hay
  un grupo actual guardado, se muestra ese grupo como única entrada. La entrada
  se persiste en la próxima escritura del historial.
- **Datos corruptos:** si el JSON no se puede leer o una entrada no se puede
  descifrar, se ignora esa entrada (o el historial vacío si corresponde) sin
  cerrar la app ni exponer el código en logs.

## Interfaz

### Inicio

La tarjeta “Tu grupo” actual sigue mostrando el grupo activo. Debajo aparece la
sección **“Historial de grupos”** cuando hay al menos una entrada en el
historial.

Cada fila del historial muestra:

1. **Nombre del grupo** como elemento principal (tipografía de título/cuerpo
   destacada). Es lo primero que se lee.
2. **Group ID** como dato secundario, más pequeño, atenuado y en tipografía
   monoespaciada; puede mostrarse truncado o completo según el espacio, pero
   nunca compite visualmente con el nombre.
3. La marca **Actual** si es el grupo activo.
4. Acciones:
   - **Volver** en grupos no actuales; los convierte en grupo actual y muestra
     el aviso de ingreso al grupo.
   - **Quitar** con diálogo de confirmación; si es el grupo actual, advierte que
     también se saldrá de él.

Mientras hay una sesión de voz activa, cambiar de grupo o quitar el grupo actual
se bloquea con un aviso claro para no interrumpir el audio. Quitar un grupo no
actual sigue permitido.

### Textos

Se agregan strings en inglés y español para:

- Título y descripción de la sección de historial.
- Acciones “Volver”, “Quitar”, “Actual” y confirmación de borrado.
- Aviso de cambio bloqueado durante una sesión activa.
- Estado vacío cuando no hay entradas.

Las guías de usuario en inglés y español explican brevemente cómo volver a un
grupo anterior y que “Salir del grupo” no borra el historial.

## Manejo de errores y seguridad

- Los códigos de invitación del historial se cifran en reposo con `GroupCipher`.
- Las operaciones de historial no registran códigos de invitación ni group IDs
  completos en logs.
- Una invitación corrupta no impide usar el resto del historial.
- Si falla volver a un grupo, se muestra un error y el grupo actual no cambia.

## Pruebas y criterios de aceptación

- Test JVM de la lógica de historial:
  - alta de una entrada nueva;
  - upsert por `groupId` sin duplicados y actualización de nombre/fecha;
  - orden por `lastUsedAt` descendente;
  - quitar una entrada y quitar el grupo actual;
  - migración desde el grupo actual cuando el historial está vacío;
  - JSON corrupto o invite que no descifra se ignora sin excepción.
- Verificación manual en emulador:
  - crear dos grupos y comprobar que ambos aparecen en el historial;
  - volver al primero y verificar que cambia el grupo actual;
  - salir del grupo y comprobar que sigue en el historial;
  - quitar una entrada con confirmación;
  - comprobar que el nombre es visualmente principal y el ID secundario;
  - con una sesión activa, comprobar que no se puede cambiar el grupo actual.
- `./gradlew :app:testDebugUnitTest` y `./gradlew :app:assembleDebug` deben
  pasar.
