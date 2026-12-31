# Third-party notices

The MIT license in LICENSE covers code written for Notes Archive Buddy. Dependencies and the model retain their own licenses.

## Model and image processing

Both clients use PaddlePaddle's [PP-LCNet_x1_0_doc_ori_onnx](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx) to detect page orientation. Builds include the original weights from revision `7330ab7039123e46af2dc03154b9969aa412c61d`. Android renames the file to `orientation.onnx`. [models.lock.json](models.lock.json) specifies sizes and SHA-256 hashes. The model uses the [Apache 2.0](LICENSES/Apache-2.0.txt) license.

Both single-page camera implementations use the unmodified DocAligner Community
LC100 document-boundary model, © DOCSAID, [Apache 2.0](LICENSES/Apache-2.0.txt).
The exact `lcnet100_h_e_bifpn_256_fp32.onnx` file from
[release 1.1.1](https://github.com/DocsaidLab/DocAligner/releases/tag/1.1.1)
is pinned by size and SHA-256 in [mobile/models.lock.json](mobile/models.lock.json)
and [native/Mac/page-model.lock.json](native/Mac/page-model.lock.json). Android
packages it as `page.onnx`. The heatmap decoders and safety checks are independent
adaptations. No training datasets are included. See the publisher's
[licensing information](https://docsaid.org/en/licensing).

- [ONNX Runtime](https://github.com/microsoft/onnxruntime/blob/main/LICENSE) — Microsoft, MIT.
- [OpenCV](https://github.com/opencv/opencv/blob/4.x/LICENSE) — Apache 2.0. The Python wrapper and bundled libraries have their own notices.

## Android

React and React Native use MIT. AndroidX, CameraX and ZXing use Apache 2.0. See [package-lock.json](mobile/package-lock.json) and [build.gradle](mobile/android/app/build.gradle) for versions. The APK includes the project, React, React Native and Apache 2.0 license texts in `assets/licenses`.

## macOS

The app bundles a separate Python 3.13 runtime with dependencies from [uv.lock](uv.lock), including NumPy, Pillow, PyYAML, OpenCV, ONNX Runtime and certifi. The build copies licenses and notices from the environment to `Contents/Resources/Licenses`. The certifi certificates ship under [MPL 2.0](LICENSES/MPL-2.0.txt). The original bundle is available from [python-certifi](https://github.com/certifi/python-certifi). Packaging uses [PyInstaller](https://pyinstaller.org/en/stable/license.html).

App tests generated the README screenshots using fictional data.
