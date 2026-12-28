"""Local Android build assets. Never read sessions or personal photos."""

import sys

from margin.files import ROOT, VAR, verified_model


def main():
    app = ROOT / "mobile/android/app"
    if "--fixture" in sys.argv:
        import cv2 as cv
        import numpy as np

        from margin.fixtures import paper, scene

        spread = scene(paper(0)[0], paper(1)[0], size=(1200, 1600))
        folder = app / "src/androidTest/assets"
        folder.mkdir(parents=True, exist_ok=True)
        assert cv.imwrite(str(folder / "spread.jpg"), spread)
        # Small, visually distinct test scans for the disposable Android library.
        for i in range(12):
            assert cv.imwrite(str(folder / f"page{i}.jpg"), paper(i)[0])
        for i in range(1, 5):
            pair = [paper(2 * i)[0], paper(2 * i + 1)[0]]
            if i == 2:
                pair[1][:] = 238
            frame = scene(*pair, size=(1200, 1600))
            if i == 3:
                frame = cv.rotate(frame, cv.ROTATE_180)
            assert cv.imwrite(str(folder / f"spread{i}.jpg"), frame)
        # API 36 imagefile sensor displays the left part of the portrait input.
        sensor = np.full_like(spread, (48, 69, 79))
        sensor[440:1160, 60:600] = cv.resize(spread, (540, 720), interpolation=cv.INTER_AREA)
        VAR.mkdir(parents=True, exist_ok=True)
        assert cv.imwrite(str(VAR / "camera.jpg"), sensor)
        # Optional second imagefile sensor for changing spreads mid-request.
        second = scene(paper(6)[0], paper(7)[0], size=(1200, 1600))
        sensor[440:1160, 60:600] = cv.resize(second, (540, 720), interpolation=cv.INTER_AREA)
        assert cv.imwrite(str(VAR / "camera-next.jpg"), sensor)
    else:
        model = verified_model("orientation") / "inference.onnx"
        folder = app / "build/generated/assets"
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "orientation.onnx").write_bytes(model.read_bytes())
        notices = folder / "licenses"
        notices.mkdir(exist_ok=True)
        for name, source in {
            "MIT.txt": ROOT / "LICENSE",
            "Apache-2.0.txt": ROOT / "LICENSES/Apache-2.0.txt",
            "NOTICE.md": ROOT / "THIRD_PARTY_NOTICES.md",
            "React.txt": ROOT / "mobile/node_modules/react/LICENSE",
            "React-Native.txt": ROOT / "mobile/node_modules/react-native/LICENSE",
        }.items():
            (notices / name).write_bytes(source.read_bytes())


if __name__ == "__main__":
    main()
