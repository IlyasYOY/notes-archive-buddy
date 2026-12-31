# Native Apple Silicon app and bundled processor.
NATIVE := .build/native
MAC_SOURCES := $(wildcard native/Mac/*.swift)
SWIFT_MAC := swiftc -swift-version 6 -target arm64-apple-macosx15.0 -module-cache-path .build/clang
MAC_LOCAL_VERSION ?= 0.3.2
MAC_VERSIONED ?= 0
MAC_OUTPUT := output/macos$(if $(filter 1,$(MAC_VERSIONED)),/$(MAC_LOCAL_VERSION))
PROCESSOR := $(NATIVE)/dist/Processor/Processor
MAC_ENV := UV_PROJECT_ENVIRONMENT=$(NATIVE)/python
MAC_PY := $(MAC_ENV) uv run --offline --no-sync --no-cache --python 3.13 python

.PHONY: setup-mac-native mac-native mac-processor check-mac-swift models-page-mac
models-page-mac:
	$(PY) -c 'from margin.mac_models import verified_page_model; verified_page_model(download=True)'
setup-mac-native:
	uv sync --locked --inexact
	$(MAC_ENV) uv sync --locked --managed-python --python 3.13 --group macos --no-dev
	$(MAKE) models-orientation models-page-mac

$(NATIVE)/keychain: native/Keychain.swift native/Mac/Makefile
	mkdir -p $(NATIVE)
	swiftc -target arm64-apple-macosx15.0 -O -module-cache-path .build/clang $< -o $@

$(NATIVE)/vision: native/Vision.swift native/Mac/Makefile
	mkdir -p $(NATIVE)
	swiftc -target arm64-apple-macosx15.0 -O -module-cache-path .build/clang $< -o $@

$(NATIVE)/book.icns: native/Mac/mark.svg scripts/mac-icon.swift
	mkdir -p $(NATIVE)/book.iconset
	swift -module-cache-path .build/clang scripts/mac-icon.swift $(NATIVE)/book.iconset
	iconutil -c icns $(NATIVE)/book.iconset

mac-processor: $(PROCESSOR)
$(PROCESSOR): scripts/mac_engine.py $(wildcard margin/*.py) models.lock.json native/Mac/page-model.lock.json uv.lock $(NATIVE)/vision $(NATIVE)/keychain native/Mac/Makefile
	$(MAKE) models-orientation models-page-mac
	@test -f $(NATIVE)/python/pyvenv.cfg || (echo 'Run make setup-mac-native' && exit 1)
	PYINSTALLER_CONFIG_DIR="$(CURDIR)/$(NATIVE)/cache" $(MAC_PY) -m PyInstaller --clean \
		--noconfirm --console --onedir --name Processor \
		--specpath "$(NATIVE)" --distpath "$(NATIVE)/dist" --workpath "$(NATIVE)/work" \
		--paths "$(CURDIR)" --add-data "$(CURDIR)/models.lock.json:." \
		--add-data "$(CURDIR)/var/models/orientation/inference.onnx:models/orientation" \
		--add-data "$(CURDIR)/var/models/orientation/inference.yml:models/orientation" \
		--add-data "$(CURDIR)/var/models/page/lcnet100_h_e_bifpn_256_fp32.onnx:models/page" \
		--add-data "$(CURDIR)/native/Mac/page-model.lock.json:native/Mac" \
		--add-binary "$(CURDIR)/$(NATIVE)/keychain:.build" --add-binary "$(CURDIR)/$(NATIVE)/vision:.build" \
		--collect-binaries onnxruntime scripts/mac_engine.py
	$@ --probe </dev/null

check-mac-swift:
	$(SWIFT_MAC) -parse-as-library -typecheck $(MAC_SOURCES)

$(NATIVE)/Notebook: $(MAC_SOURCES) native/Mac/Makefile
	mkdir -p $(NATIVE)
	$(SWIFT_MAC) -parse-as-library -O $(MAC_SOURCES) -o $@

mac-native: $(NATIVE)/Notebook $(NATIVE)/book.icns $(PROCESSOR)
	bash scripts/mac-native.sh "$(MAC_LOCAL_VERSION)" "$(MAC_VERSIONED)"

.PHONY: test-mac-native test-mac-window test-mac-bundle test-mac-launch
$(NATIVE)/NativeTests: $(MAC_SOURCES) $(wildcard native/Mac/Tests/*.swift) native/Mac/Makefile
	mkdir -p $(NATIVE)
	$(SWIFT_MAC) -parse-as-library -D NAB_TESTS $(MAC_SOURCES) native/Mac/Tests/*.swift -o $@

test-mac-window: $(NATIVE)/NativeTests
	$(MAC_PY) -m scripts.mac_test window

test-mac-bundle: mac-native
	NAB_TEST_MAC_OUTPUT="$(MAC_OUTPUT)" $(PY) -m scripts.mac_test bundle

test-mac-launch: mac-native $(NATIVE)/NativeTests
	$(NATIVE)/NativeTests --launch "$(CURDIR)/$(MAC_OUTPUT)/Notes Archive Buddy.app"

test-mac-native: test-mac-window test-mac-bundle test-mac-launch

.PHONY: test-sync-local
test-sync-local:
	$(PY) -m scripts.sync_test

.PHONY: test-sync-android test-sync-vpn sync-test-apks
sync-test-apks: android-assets android-fixture $(NATIVE)/NativeTests
	cd mobile/android && ./gradlew -PuiTest assembleDebug assembleDebugAndroidTest

test-sync-android: sync-test-apks
	$(PY) -m scripts.sync_android_test

test-sync-vpn: sync-test-apks
	$(PY) -m scripts.sync_device_test

.PHONY: mac-version
mac-version:
	@printf '%s\n' "$(MAC_LOCAL_VERSION)"
