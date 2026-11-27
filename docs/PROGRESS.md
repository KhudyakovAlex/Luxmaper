# Luxmaper — текущее состояние проекта (handoff для агентов)

*Обновлено: 27.11.2026*

## 1. Что уже сделано и проверено вживую (Этап 1 — Позиционирование)

**Этап 1 (ARCore-позиционирование на плане этажа) завершён и проверен на реальном обходе квартиры (46.2 м, все 4 комнаты + коридор).**

- Траектории «туда» и «обратно» по коридору, Комнате 2 и Комнате 3 совпадают с точностью **~15–20 см**, дрейф на 46 м минимальный, все дверные проёмы проходятся чисто.
- Реализована привязка ARCore → 2D-план этажа:
  - Старт в 1 нажатие (**«Старт»**) от входной двери (`X=5.60, Y=6.90`, 60 см от полотна, взгляд `0°` вверх по коридору).
  - Выравнивание оси по коридору в 1 нажатие (**«Конец кор.»**) — снимает начальный перекос руки (~10–12°) через 2-точечный поворот (`CoordinateTransform.fromTwoPoints`, масштаб `1:1`) с пересчётом уже пройденного трека и поставленных точек.
  - Защита от единичных выбросов / разлёта VIO (`MainActivity.kt`), мягкая перепривязка без лишнего пересоздания сессии.
  - Переключатель движков (ARCore по умолчанию + запасные `Шаги+Гиро` и `Ширик VIO`).
  - На плане временно расставлены 4 контрольные точки на серединах стен (`К1 лев`, `К2 прав`, `К3 лев`, `К4 лев`) для замера ошибки в сантиметрах.

## 2. Тестовое устройство и окружение сборки

- **Основной телефон:** **Samsung Galaxy A37 5G (`SM-A376E`, Android 16)**, ADB serial `RFGL93MZ60E`.
  - Официально поддерживает **Google ARCore** (`com.google.ar.core` v1.57.x) и **Depth API**.
  - Есть датчики: `LSM6DSVTR` (200 Гц Gyro/Accel), `Samsung Game Rotation Vector`, `Step Detector`, `STK61A10 Light` / `STK61A10 Light CCT`.
- **JDK:** `D:\Android\jdk-21`
- **Android SDK:** `C:\Users\Admin\AppData\Local\Android\Sdk` (`adb.exe` в `platform-tools\adb.exe`)
- **Команды сборки и установки (PowerShell):**
  ```powershell
  $env:JAVA_HOME = "D:\Android\jdk-21"
  $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
  .\gradlew.bat assembleDebug testDebugUnitTest --no-daemon
  & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r "D:\Git\Luxmaper\app\build\outputs\apk\debug\app-debug.apk"
  & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -n com.luxmaper.app/.MainActivity
  ```

## 3. Критические грабли, которые уже решены (НЕ ломать!)

1. **`HIGH_SAMPLING_RATE_SENSORS` в `AndroidManifest.xml` — ОБЯЗАТЕЛЕН!**
   - Без `<uses-permission android:name="android.permission.HIGH_SAMPLING_RATE_SENSORS" />` Android 16 блокирует ARCore подписку на 200 Гц IMU (`Failed to register sensor to queue 0 with error -1`), и VIO начинает улетать в миллиарды метров или врать по масштабу в 3–4 раза.
2. **Настройки ARCore в `ArCoreSessionRenderer.kt`:**
   - `focusMode = Config.FocusMode.FIXED` (при `AUTO` автофокус сбивает трекинг и мигает статус).
   - `updateMode = Config.UpdateMode.BLOCKING` (синхронизация с 30 Гц камеры, без холостого 120 Гц спина).
   - `planeFindingMode = Config.PlaneFindingMode.HORIZONTAL` (помогает удерживать масштаб 1:1).
   - `depthMode = Config.DepthMode.DISABLED` (dense `motion_stereo` на A37 грузит CPU; включать только осознанно при необходимости).
   - Не выбирать вручную `configs.first()` — оставлять дефолтный `CameraConfig` ARCore.
3. **Стабильность UI / Compose (`PositioningScreen.kt`, `MainActivity.kt`):**
   - `latestArPose` хранится обычным полем (не `mutableStateOf`), иначе корневой `setContent` перекомпозится 30 раз/сек.
   - Гистерезис `1.5 сек` на переход `TRACKING -> PAUSED`, чтобы короткие сбои не мигали шапкой и кнопкой «Старт».
   - `StatusHeader` имеет фиксированную высоту (`maxLines = 1, softWrap = false`) и отдельное поле `infoBanner` (чтобы кадры ARCore не затирали сообщения о калибровке и ошибках).
   - Контейнер вокруг `GLSurfaceView` — без `.clip(RoundedCornerShape(...))`, чтобы избежать артефактов/дёргания SurfaceView в HWC.
   - При экстренном пересоздании `Session` обязательно сначала `glSurfaceView?.onPause()`, потом `close()`/`Session(this)`, потом `glSurfaceView?.onResume()` (иначе чёрный экран камеры).

## 4. Геометрия плана этажа (`FloorPlan.kt`)

Тестовый план квартиры пользователя (`SampleFloorPlans.userSketchPlan()`, `10.60 × 9.50 м`, id `user_sketch_v2`).
Размеры комнат — **внутренние** (рулетка), **все стены 0.10 м**. Начало координат — внешний угол левой верхней стены. Стены — осевые линии (штрих 0.10 м), полигоны комнат — по внутренним граням.
- **Комната 1:** `x=[0.10, 3.50]`, `y=[0.10, 2.90]`, дверь `0.80 м` на оси `x=3.55, y=[1.90, 2.70]`.
- **Комната 2:** `x=[6.50, 10.50]`, `y=[0.10, 2.90]`, дверь `0.80 м` на оси `x=6.45, y=[1.90, 2.70]`.
- **Комната 3:** `x=[0.10, 4.90]`, `y=[3.00, 6.50]`, проём `1.60 м` на оси `x=4.95, y=[4.20, 5.80]`.
- **Комната 4:** `x=[0.80, 4.70]`, `y=[6.60, 9.40]`, правая стена `1.90 м` снизу, выше — проход `0.90 м` (`y=[6.60, 7.50]`) в прихожую.
- **Коридор:** `x=[5.00, 6.40]` (1.40 м), верхняя часть `x=[3.60, 6.40]`, `y=[1.90, 2.90]`; входная стена — ось `y=7.55` (внутр. грань `7.50`), прихожая `1.60 м`, дверь `0.80 м` `x=[5.20, 6.00]`.
- **Старт:** `Point2D(5.60f, 6.90f)`, `heading = 0°`. **Точка «Конец кор.»:** `FloorPlan.alignmentPoint = (5.60, 2.30)`, 4.60 м от старта.
- **Контрольные точки** (внутренние грани, середины стен): К1 `(0.10, 1.50)`, К2 `(10.50, 1.50)`, К3 `(0.10, 4.75)`, К4 `(0.80, 8.00)`.

## 5. Ключевые файлы проекта

- `app/src/main/AndroidManifest.xml` — права (`CAMERA`, `HIGH_SAMPLING_RATE_SENSORS`), ARCore `optional`.
- `app/src/main/java/com/luxmaper/app/MainActivity.kt` — жизненный цикл ARCore, защита от разлёта VIO, 2-точечное выравнивание оси, переключение движков, сбор точек замера.
- `app/src/main/java/com/luxmaper/app/ar/ArCoreSessionRenderer.kt` — рендерер ARCore (`BLOCKING`, `FIXED`, `HORIZONTAL`, гистерезис 1.5 сек).
- `app/src/main/java/com/luxmaper/app/ar/BackgroundRenderer.kt` — GLES20 OES-фон камеры для ARCore.
- `app/src/main/java/com/luxmaper/app/positioning/CoordinateTransform.kt` — 2D-преобразование `ARCore (X, Z, heading) -> План (X, Y, heading)` (1 точка + угол, 2 точки, 2 точки с масштабом).
- `app/src/main/java/com/luxmaper/app/model/FloorPlan.kt`, `PositionState.kt` — модели плана, позы, точек замера (поле `lux: Float?` уже заготовлено).
- `app/src/main/java/com/luxmaper/app/ui/FloorPlanCanvas.kt`, `PositioningScreen.kt` — интерактивный 2D-план (pan/zoom), AR превью, шапка и панель управления.
- Запасные модули: `PdrTracker.kt`, `FloorPlanCollision.kt`, `VisualOdometryMath.kt`, `UltrawideCameraController.kt`.
- Юнит-тесты (все зелёные): `CoordinateTransformTest.kt`, `FloorPlanCollisionTest.kt`, `VisualOdometryMathTest.kt`.

## 6. Что делать дальше (Этап 2)

1. **Люксометр (измерение освещённости в люксах):**
   - Оценка освещённости по кадрам камеры ARCore (`frame.acquireCameraImage()` + экспозиция/ISO/яркость или `LightEstimate` / `Sensor.TYPE_LIGHT` `STK61A10` как вспомогательный/калибровочный источник).
   - Калибровка коэффициента перевода в люксы (по эталонному люксометру или известному источнику).
   - Автоматическая запись замеров вдоль маршрута (например, каждые `0.3–0.5 м`) + ручные точки.
2. **Тепловая карта освещённости (Heatmap) поверх плана этажа:**
   - Интерполяция (IDW / сетка) замеров внутри полигонов комнат, цветовая шкала и легенда в люксах (с учётом нормативов ГОСТ/СНиП).
3. **Проекты и планы этажей:**
   - Загрузка пользовательского плана (изображение/PDF), задание масштаба, сохранение/экспорт сессий обхода.
