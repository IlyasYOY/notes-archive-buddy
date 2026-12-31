SHELL := /bin/sh
PY = uv run --offline --no-sync --no-cache python
.PHONY: help setup models-orientation models-page test test-model check
help:
	@printf '%s\n' 'make setup && make check          Offline tests after setup' \
	'make setup-mac-native && make mac-native      Build the macOS app' \
	'make android-setup && make android-apk        Build Android preview' \
	'make android-check                            TypeScript and unit tests' \
	'make test-mac-native                          Synthetic Mac acceptance' \
	'make test-sync-local                          Sync with temporary archives'

setup:
	uv sync --locked --inexact

models-page:
	$(PY) -m scripts.android_assets --models

models-orientation:
	$(PY) -c 'from margin.files import verified_model; verified_model("orientation", download=True)'

test-model:
	$(PY) -m pytest -q tests/test_remote.py tests/test_mac_engine.py

test:
	$(PY) -m pytest -q

check: test
	$(PY) -m ruff check margin tests scripts
	$(PY) -m ruff format --check margin tests scripts

.PHONY: android-setup android-assets android-check android-apk android-release android-fixture android-test
android-setup:
	uv sync --locked --inexact
	$(MAKE) models-orientation models-page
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

include native/Mac/Makefile
