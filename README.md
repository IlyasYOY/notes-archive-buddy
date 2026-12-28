# Notes Archive Buddy

[![Android](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/android.yml)
[![macOS](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/macos.yml/badge.svg?branch=main)](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/macos.yml)

Сканируй бумажные тетради на телефоне или Mac. Приложение находит границы листа, выравнивает снимок, делит разворот на страницы и сохраняет оригинал. Сначала можно отснять всю тетрадь, затем разобрать листы из «Стопки».

<table>
<tr><th>Android</th><th>macOS</th></tr>
<tr>
<td><img src="docs/images/android.png" alt="Обложка тетради в карусели Android" width="180"></td>
<td><img src="docs/images/macos.png" alt="Открытая тетрадь с шестью вымышленными страницами на Mac" width="590"></td>
</tr>
</table>

Скриншоты получены на вымышленных данных. **Проект в разработке.** Сохраняй бумажные оригиналы и отдельную резервную копию архива.

## Первые шаги

1. [Установи Android-клиент](mobile/README.md) или [приложение для Mac через Homebrew](native/Mac/README.md#homebrew). Каждый клиент работает самостоятельно.
2. Открой фото пробного разворота. Проверь четыре угла, выбери разворот или одну страницу и отправь результат в «Стопку».
3. Создай тетрадь и перенеси в неё листы. Оригинал доступен и после правки границ.
4. Если нужны обе копии, [свяжи устройства по Wi-Fi](docs/SYNC.md). Когда оба приложения открыты в общей сети, они обмениваются изменениями. Удаление из общей корзины тоже синхронизируется.

Для сканирования, импорта и обмена ключ не нужен. По твоей команде приложение отправит выбранные сканы и инструкции в OpenAI API для распознавания. Это может стоить денег. [Что хранится и передаётся](PRIVACY.md).

## Установка и сборка

### macOS через Homebrew

Для Apple Silicon на macOS 15 и новее. Сначала проверь [Cask](Casks/notes-archive-buddy.rb). Приложение подписано локально, без нотариального заверения Apple.

```sh
brew tap ilyasyoy/notes-archive-buddy https://github.com/IlyasYOY/notes-archive-buddy.git
brew trust --cask ilyasyoy/notes-archive-buddy/notes-archive-buddy
brew install --cask --require-sha ilyasyoy/notes-archive-buddy/notes-archive-buddy
```

Если твоя версия Homebrew не поддерживает `brew trust`, пропусти эту команду. [Обновление, ограничения и переход со старых версий](native/Mac/README.md#homebrew).

### Сборка из исходников

| Клиент | Требования | Сборка из корня проекта |
| --- | --- | --- |
| [Android](mobile/README.md#локальная-сборка) | Android 10+, arm64. Для сборки нужны JDK 17, SDK 36, Node.js 22.11+, Make и uv | `make android-setup`, затем `NAB_BUILD=26 make android-apk` |
| [Mac](native/Mac/README.md#запуск) | Apple Silicon, macOS 15+, Swift 6.2+, Make и uv | `make setup-mac-native`, затем `make mac-native` |

При подготовке сборки загружаются зависимости и [модель ориентации](models.lock.json). В [Releases](https://github.com/IlyasYOY/notes-archive-buddy/releases) выбирай APK для Android и DMG для нативного Mac. Если подходящего выпуска ещё нет, используй исходники. Старые ZIP для Mac открывают браузерный прототип.

**Переход на Mac.** Нативное приложение начинает с пустой библиотеки. Архивы прежних версий остаются на диске. Для обмена с телефоном нужно заново создать пару. [Установка через Homebrew и переход со старых версий](native/Mac/README.md#homebrew).

## Разработка

`make setup` готовит Python-окружение. `make check` запускает автономные тесты и Ruff. Проверки клиентов, включая обмен на эмуляторе, описаны в [руководстве для участников](CONTRIBUTING.md).

[Устройство проекта](docs/PRODUCT.md) · [Проверки](docs/STATUS.md) · [Выпуск](docs/RELEASE.md) · [Сообщить об ошибке](https://github.com/IlyasYOY/notes-archive-buddy/issues/new) · [Безопасность](SECURITY.md) · [MIT](LICENSE) · [Сторонние компоненты](THIRD_PARTY_NOTICES.md)
