# Mi Jornal Control

Aplicación Android independiente para registrar jornadas laborales, horarios, tarifas, feriados y pagos recibidos.

## Estado
Primera versión inicial (MVP). La aplicación permite:
- Crear un perfil local (nombre, país y moneda).
- Configurar una tarifa diaria normal y una tarifa especial opcional para feriados.
- Registrar jornadas con fecha, entrada, salida, descanso, tarifa y marca de feriado.
- Consultar horas trabajadas e importe estimado por jornada.
- Registrar pagos recibidos y consultar el saldo pendiente.
- Guardar los datos localmente en el dispositivo.

Los datos se guardan en el teléfono. Esta versión no sincroniza datos entre dispositivos ni verifica automáticamente la legislación laboral de cada país. El usuario configura sus propias tarifas.

## Requisitos
- Android Studio o un entorno compatible con Gradle.
- JDK 17.
- Android SDK 35.

## Compilar localmente
Con Gradle 8.9 y JDK 17:
```bash
gradle assembleDebug
```
El APK se genera en `app/build/outputs/apk/debug/app-debug.apk`.

## Compilar con GitHub Actions
1. Sube el contenido del ZIP a la raíz del repositorio `mi-jornal-control`.
2. En GitHub, abre **Settings > Secrets and variables > Actions** y crea estos Repository secrets:
   - `ANDROID_KEYSTORE_BASE64`: contenido Base64 del archivo `.jks`.
   - `ANDROID_KEYSTORE_PASSWORD`: contraseña del almacén.
   - `ANDROID_KEY_ALIAS`: alias de la clave.
   - `ANDROID_KEY_PASSWORD`: contraseña de la clave.
3. Abre **Actions** y ejecuta el flujo **Android Build** (o haz un push).
4. Descarga el APK/AAB desde **Artifacts**.

## Firma Android
No subas el archivo `.jks` ni las contraseñas al repositorio. Conserva varias copias seguras del keystore. Perder la clave puede impedir actualizar una aplicación instalada con esa misma identidad de firma.

Para convertir el keystore a Base64 en Termux:
```bash
base64 -w 0 ~/firma-tercer-programa/tercer-programa-release.jks
```
Copia el resultado completo a `ANDROID_KEYSTORE_BASE64`. Si Termux no admite `-w 0`, usa:
```bash
base64 ~/firma-tercer-programa/tercer-programa-release.jks | tr -d '\n'
```

## Identidad de la aplicación
- Nombre: Mi Jornal Control
- Application ID: `com.mijornalcontrol.app`
- Alias esperado: `tercerprograma`
