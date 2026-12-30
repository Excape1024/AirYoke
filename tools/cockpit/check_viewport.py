"""离线座舱画布回归。需要 Python Playwright 和 Chromium。窗口安全区为测试输入。"""
import argparse
import shutil
import zipfile
from pathlib import Path
from playwright.sync_api import sync_playwright

# 窗口宽、高、左和右安全区均为 CSS 像素。第一组模拟 3120×1440 设备，左侧预留 126 像素。
CASES = [(1040, 480, 42, 0, 3), (1040, 480, 0, 42, 3),
         (1280, 591, 52, 0, 1), (640, 360, 0, 0, 2), (800, 360, 28, 0, 3),
         (840, 360, 0, 0, 3), (1280, 800, 0, 0, 2), (1024, 768, 0, 0, 2),
         (760, 720, 0, 0, 2)]
BASE = dict(ac=1, connected=False, calibrated=False, valid=False, ap=False, apLabel="",
            athr=False, manual=False, yoke=True, takeoverText="", hasThrottle=False,
            throttle=0, engine1=None, engine2=None, thrust=None, rudder=0, spoilers=0,
            flaps=0, flapCount=5, flapReady=False, arm=False, park=False, parkText="驻车",
            brake=False, gear=None, nws=0, trim=False, flight="— kt   ·   — ft", engine="",
            notice="等待连接", feedback="等待连接", roll=0, pitch=0)
LIVE = dict(BASE, valid=True, calibrated=True, connected=True, hasThrottle=True, flapReady=True,
            engine1=.65, engine2=.65, thrust=.65, throttle=.65, feedback="已连接", notice="")
FRAMES = {
    "A320": BASE,
    "A320-live": dict(LIVE, flight="325 kt  ·  10,000 ft", engine="N1① 52.8%   ·   N1② 50.0%", ap=True),
    "F18": dict(LIVE, ac=4, flight="300 kt  9000 ft  300 ft/min\nM 0.50  迎角 3.2°  1.0 G",
                manual=True, gear=False, trim=True, roll=-8, pitch=4, flapCount=3),
    "F18-empty": dict(BASE, ac=4, trim=True),
}


def check_window(browser, document, size, save):
    w, h, left, right, scale = size
    page = browser.new_page(viewport={"width": w, "height": h}, device_scale_factor=scale)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.set_content(f'<body style="margin:0;background:#f1f2f6"><iframe style="display:block;border:0;'
                     f'margin-left:{left}px;width:{w-left-right}px;height:{h}px"></iframe></body>')
    frame = page.frames[1]
    # 仅在测试副本导出只读布局，APK 不开放脚本入口。
    marker = "window.airFrame = "
    assert document.count(marker) == 1
    frame.set_content(document.replace(marker, "window.testLayout=()=>[W,H,getLayout()];" + marker))
    reference = None
    radii = []
    for name, state in FRAMES.items():
        result = frame.evaluate("s=>window.airFrame(s,[])", state)
        assert result["glassMode"] == "webgl", result
        frame.evaluate("()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done())))")
        if save and name in ("A320", "F18"):
            frame.wait_for_function("()=>window.testLayout()[2].center.trimT > .98" if state["trim"]
                                    else "()=>window.testLayout()[2].center.trimT < .02")
            page.wait_for_timeout(1350)
            page.screenshot(path=save / f"{name}.png")
        dw, dh, layout = frame.evaluate("()=>window.testLayout()")
        viewport = frame.locator("#screenContainer").bounding_box()
        assert viewport["x"] >= left - .05 and viewport["y"] >= -.05
        assert viewport["x"] + viewport["width"] <= w - right + .05
        assert viewport["y"] + viewport["height"] <= h + .05
        assert abs(viewport["width"] / dw - viewport["height"] / dh) * dh < .1
        cols = [layout[k]["card"] for k in ("throttle", "center", "spoilers", "actions", "flaps")]
        assert all(a["x"] + a["w"] < b["x"] for a, b in zip(cols, cols[1:]))
        assert cols[0]["x"] > 0 and cols[-1]["x"] + cols[-1]["w"] < dw
        assert layout["cardBottom"] < dh and len(layout["topCapsules"]) == 5
        if reference is None:
            reference = cols
        assert cols == reference
        c = layout["center"]
        assert c["hasSecondLine"] == bool(state["engine"] or "\n" in state["flight"])
        assert c["attCy"] - c["attR"] - 5 >= c["card"]["y"] + (48 if c["hasSecondLine"] else 32) - .001
        assert c["attCy"] + c["attR"] + 5 <= c["chipY"] - 11 + .001
        radii.append(c["attR"])
    assert radii[0] == radii[3] > radii[1] == radii[2]
    assert not errors, errors
    page.close()
    print(f"PASS {w*scale}x{h*scale} edges={left*scale},{right*scale} webgl=4 "
          f"radii={radii[0]:.2f},{radii[1]:.2f}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--out", type=Path, help="保存首组 A320、F18 合成数据渲染图")
    args = parser.parse_args()
    src = Path(__file__).resolve().parents[2] / "app/src/main/assets/cockpit.html"
    document = src.read_bytes()
    if args.apk:
        with zipfile.ZipFile(args.apk) as apk:
            assert document == apk.read("assets/cockpit.html")
    if args.out:
        args.out.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=shutil.which("chromium"),
                                    args=["--enable-unsafe-swiftshader", "--use-angle=swiftshader"])
        for i, case in enumerate(CASES):
            check_window(browser, document.decode(), case, args.out if i == 0 else None)
        browser.close()


if __name__ == "__main__":
    main()
