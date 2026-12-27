SHELL := /bin/sh
PY = uv run --offline --no-sync --no-cache python
MARGIN = $(PY) -m margin
RUN = $(PY) -m margin.runner
SET ?= fixtures
ENGINE ?= pp
ENGINES ?= pp
PORT ?= 0
MODE ?=
ROTATION ?=
MAC := $(filter Darwin,$(shell uname -s))
.PHONY: help setup setup-prepare models-orientation test-model setup-mlx models-qwen setup-vl models models-vl models-crnn models-pp6 bench-pp6 samples capture serve replay recognize \
        fixtures projected test check test-browser benchmark bench-ocr bench-identity bench-public \
        bench-extra score report vision check-vision processing bench-processing setup-browser test-public-browser bench-browser test-report compare-photos

help:
	@printf '%s\n' 'make setup-prepare Подготовить окружение для фото и камеры без весов OCR' \
	'make setup         Добавить локальный OCR PP'  \
	'make capture       Открыть захват локально' \
	'make mac-native    Собрать локальное приложение macOS после make setup-mac-native' \
	'make test-mac-native Проверить приложение на вымышленных данных' \
	'make test          Проверить обработку без камеры и моделей' \
	'make benchmark     Проверить синтетические страницы и обложки' \
	'make bench-public  Сравнить OCR на открытом почерке после make samples' \
	'make report        Собрать отчёт по результатам из var/'

setup: setup-prepare
	$(MAKE) models

setup-prepare:
	uv sync --locked --inexact
	$(MAKE) $(if $(MAC),vision .build/keychain) models-orientation

setup-mlx:
	uv sync --locked --project native/mlx --no-install-project

models-qwen:
	$(MARGIN) models qwen

setup-vl:
	uv sync --locked --inexact --group vl

setup-browser:
	uv sync --locked --inexact --group browser

models:
	$(MARGIN) models det rec

models-orientation:
	$(MARGIN) models orientation

models-vl:
	$(MARGIN) models vl

models-pp6:
	$(MARGIN) models pp6

models-crnn:
	$(MARGIN) models crnn

samples:
	$(MARGIN) samples

vision: .build/vision
.build/vision: native/Vision.swift
	mkdir -p .build
	swiftc -O -module-cache-path .build/clang $< -o $@

check-vision: vision
	printf '%s\n' '{"op":"info"}' | .build/vision

.PHONY: test-keychain
.build/keychain: native/Keychain.swift
	mkdir -p .build
	swiftc -O -module-cache-path .build/clang $< -o $@

test-keychain: .build/keychain
	swiftc -D KEYCHAIN_TEST -module-cache-path .build/clang native/Keychain.swift -o .build/keychain-test
	.build/keychain-test

capture: $(if $(MAC),.build/keychain)
	$(MARGIN) capture --port "$(PORT)"

serve: $(if $(MAC),.build/keychain)
	$(MARGIN) capture --no-open --port "$(PORT)"

replay:
	@test -n "$(VIDEO)" || (echo 'Нужен VIDEO=sessions/<серия>/clip-01.webm' && exit 2)
	$(MARGIN) replay "$(VIDEO)" $(if $(MODE),--mode "$(MODE)") $(if $(ROTATION),--rotation "$(ROTATION)")

recognize:
	@test -n "$(SESSION)" || (echo 'Нужен SESSION=<идентификатор-серии>' && exit 2)
	$(MARGIN) recognize "$(SESSION)" --engines $(ENGINES) $(if $(ALL_VARIANTS),--all-variants)

fixtures:
	$(PY) -m margin.fixtures

projected:
	$(PY) -m margin.fixtures projected

processing:
	$(PY) -m margin.fixtures processing

bench-processing: processing $(if $(MAC),vision)
	$(RUN) processing pp
	$(if $(MAC),$(RUN) processing vision)
	$(MARGIN) score processing

test:
	$(PY) -m pytest -q

check: test
	$(PY) -m ruff check margin tests scripts native/mlx/worker.py
	$(PY) -m ruff format --check margin tests scripts native/mlx/worker.py
	node --check web/studio.js
	node --check web/library.js
	node --check web/model.js
	node --check web/photos.js
	node --check web/encoder.js
	node --check web/reader.js

bench-browser:
	$(RUN) demo pp
	$(if $(MAC),$(RUN) demo vision)
	$(RUN) demo crnn
	$(MARGIN) score demo
	$(PY) -m margin.report

test-report: report
	$(PY) -m scripts.report_test

test-public-browser:
	$(PY) -m scripts.browser_test --handwriting

test-model:
	$(PY) -m scripts.model_test

test-browser: fixtures
	$(PY) -m scripts.browser_test

bench-ocr:
	$(RUN) "$(SET)" "$(ENGINE)"
	$(MARGIN) score "$(SET)"

bench-identity: $(if $(MAC),vision)
	$(PY) -m margin.identity $(if $(MAC),--vision)

bench\:ocr: bench-ocr
bench\:identity: bench-identity

benchmark: fixtures bench-identity
	$(RUN) fixtures pp
	$(if $(MAC),$(RUN) fixtures vision)
	$(MARGIN) score fixtures
	$(PY) -m margin.report

bench-public: projected $(if $(MAC),vision)
	$(RUN) public pp
	$(RUN) projected pp
	$(RUN) sideways pp
	$(if $(MAC),$(RUN) public vision)
	$(if $(MAC),$(RUN) projected vision)
	$(if $(MAC),$(RUN) sideways vision)
	$(MARGIN) score public
	$(MARGIN) score projected
	$(MARGIN) score sideways
	$(MAKE) bench-processing

bench-pp6: processing
	$(RUN) public pp6 --source HWR200
	$(RUN) projected pp6 --source HWR200
	$(RUN) sideways pp6
	$(RUN) processing pp6 --source HWR200
	$(MARGIN) score public
	$(MARGIN) score projected
	$(MARGIN) score sideways
	$(MARGIN) score processing

bench-extra: processing
	$(RUN) processing crnn --source HWR200
	$(MARGIN) score processing
	$(RUN) public crnn
	$(RUN) sideways crnn
	$(RUN) public crnn-tight --variants original --source HWR200
	$(RUN) projected crnn --source HWR200
	$(RUN) projected crnn-tight --source HWR200
	$(RUN) public vl --variants original
	$(MARGIN) score public
	$(MARGIN) score projected
	$(MARGIN) score sideways

compare-photos:
	@test -n "$(PHOTOS)" -a -n "$(REFERENCE)" || (echo 'Укажи PHOTOS=private/... и REFERENCE=private/...' && exit 2)
	$(PY) -m margin.reader "$(PHOTOS)" "$(REFERENCE)"

score:
	$(MARGIN) score "$(SET)"

report:
	$(PY) -m margin.report

.PHONY: android-setup android-assets android-check android-apk android-release android-fixture android-test
android-setup:
	uv sync --locked --inexact
	$(MAKE) models-orientation
	cd mobile && npm ci --no-audit --no-fund

android-assets:
	$(PY) -m scripts.android_assets
	cd mobile && npm run bundle

android-check:
	cd mobile && npm run typecheck && npm test

android-apk: android-assets
	cd mobile/android && ./gradlew -Pphone assemblePreview

android-release: android-assets
	@test -n "$$NAB_STORE" && test -n "$$NAB_BUILD"
	cd mobile/android && ./gradlew assembleRelease

android-fixture:
	$(PY) -m scripts.android_assets --fixture

android-test: android-assets android-fixture
	cd mobile/android && ./gradlew -PuiTest assembleDebug assembleDebugAndroidTest
	$(PY) -m scripts.android_test

.PHONY: mac-app mac-sign
MAC_VERSION ?= 0.1.1
mac-app: vision .build/keychain models-orientation
	MAC_VERSION="$(MAC_VERSION)" bash scripts/mac-build.sh

mac-sign:
	bash scripts/mac-sign.sh

include native/Mac/Makefile
