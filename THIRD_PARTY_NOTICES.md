# Сторонние компоненты

MIT в файле LICENSE относится к собственному коду Notes Archive Buddy. Зависимости и модель сохраняют свои лицензии.

## Модель и обработка изображений

Оба клиента используют [PP-LCNet_x1_0_doc_ori_onnx](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx) от PaddlePaddle для определения ориентации листа. В сборку попадают исходные веса из ревизии `7330ab7039123e46af2dc03154b9969aa412c61d`. Android переименовывает файл в `orientation.onnx`. Размеры и SHA-256 заданы в [models.lock.json](models.lock.json). Лицензия модели — [Apache 2.0](LICENSES/Apache-2.0.txt).

- [ONNX Runtime](https://github.com/microsoft/onnxruntime/blob/main/LICENSE) — Microsoft, MIT.
- [OpenCV](https://github.com/opencv/opencv/blob/4.x/LICENSE) — Apache 2.0. У Python-обёртки и включённых библиотек собственные уведомления.

## Android

React и React Native распространяются по MIT. AndroidX, CameraX и ZXing используют Apache 2.0. Версии указаны в [package-lock.json](mobile/package-lock.json) и [build.gradle](mobile/android/app/build.gradle). В APK каталог `assets/licenses` содержит тексты лицензий проекта, React, React Native и Apache 2.0.

## macOS

Внутри приложения находится отдельный Python 3.13 с зависимостями из [uv.lock](uv.lock), включая NumPy, Pillow, PyYAML, OpenCV, ONNX Runtime и certifi. Файлы лицензий и уведомлений копируются из собранного окружения в `Contents/Resources/Licenses`. Сертификаты certifi поставляются по [MPL 2.0](LICENSES/MPL-2.0.txt). Исходный набор доступен в [python-certifi](https://github.com/certifi/python-certifi). Упаковка выполняется [PyInstaller](https://pyinstaller.org/en/stable/license.html).

Скриншоты в README получены на вымышленных данных тестами приложения.
