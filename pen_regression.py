"""Browser regression for pen editing and route completion."""

from pathlib import Path

from playwright.sync_api import sync_playwright


HTML = Path(__file__).with_name("index.html")
TEST_URL = HTML.as_uri() + "#codex-pen-regression"


def close(a, b, tolerance=1e-5):
    assert abs(a - b) < tolerance, (a, b)


def run():
    with sync_playwright() as pw:
        browser = pw.chromium.connect_over_cdp("http://127.0.0.1:9222")
        context = browser.contexts[0]
        page = next((tab for tab in context.pages if tab.url == TEST_URL), None) or context.new_page()
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.goto(TEST_URL)
        page.reload()

        def xy(x, z):
            size = page.evaluate("({ width: innerWidth, height: innerHeight })")
            return size["width"] / 2 + x * 34, size["height"] / 2 + z * 34

        def click(x, z):
            page.mouse.click(*xy(x, z))

        def drag(x, z, to_x, to_z):
            page.mouse.move(*xy(x, z))
            page.mouse.down()
            page.mouse.move(*xy(to_x, to_z), steps=5)
            page.mouse.up()

        def data():
            return page.evaluate("iceBoatLab.exportData()")

        page.locator('[data-tool="route"]').click()
        click(0, 0)
        drag(4, 4, 6, 4)
        drag(8, 0, 10, 0)
        routes = data()["routes"]
        assert len(routes) == 2, routes
        close(routes[0]["points"][3]["x"], routes[1]["points"][0]["x"])
        close(routes[0]["points"][3]["z"], routes[1]["points"][0]["z"])
        close(routes[0]["points"][3]["x"] - routes[0]["points"][2]["x"],
              routes[1]["points"][1]["x"] - routes[1]["points"][0]["x"])
        close(routes[0]["points"][3]["z"] - routes[0]["points"][2]["z"],
              routes[1]["points"][1]["z"] - routes[1]["points"][0]["z"])

        # Existing shared anchor turns its two handles together while held.
        page.mouse.move(*xy(4, 4))
        page.mouse.down()
        page.mouse.move(*xy(4, 6), steps=5)
        live = data()["routes"]
        close(live[0]["points"][2]["x"], 4)
        close(live[0]["points"][2]["z"], 2)
        close(live[1]["points"][1]["x"], 4)
        close(live[1]["points"][1]["z"], 6)
        page.mouse.up()

        # A visible control handle can also be dragged in pen mode.
        page.mouse.move(*xy(6, 0))
        page.mouse.down()
        page.mouse.move(*xy(6, -2), steps=5)
        live = data()["routes"]
        close(live[1]["points"][2]["z"], -2)
        page.mouse.up()

        page.locator('[data-tool="bezier"]').click()
        click(-4, -2)
        drag(-2, -2, -1, -2)
        click(0, -4)
        curves = data()["curves"]
        assert len(curves) == 2, curves
        close(curves[0]["points"][3]["x"] - curves[0]["points"][2]["x"],
              curves[1]["points"][1]["x"] - curves[1]["points"][0]["x"])
        close(curves[0]["points"][3]["z"] - curves[0]["points"][2]["z"],
              curves[1]["points"][1]["z"] - curves[1]["points"][0]["z"])

        # Ice handles must change the rasterized curve before mouseup too.
        page.mouse.move(*xy(-2, -2))
        page.mouse.down()
        page.mouse.move(*xy(-2, 0), steps=5)
        live = data()["curves"]
        close(live[0]["points"][2]["x"], -2)
        close(live[0]["points"][2]["z"], -4)
        close(live[1]["points"][1]["x"], -2)
        close(live[1]["points"][1]["z"], 0)
        page.mouse.up()

        # The width field applies to pen curves beyond the old 16-block cap.
        page.locator("#width").fill("96")
        click(-8, -8)
        click(-6, -8)
        assert data()["curves"][-1]["width"] == 96

        # A wide painted stroke uses the same width and stays serializable.
        page.locator('[data-tool="paint"]').click()
        click(0, 0)
        assert len(data()["tiles"]) > 5000

        snapshot = data()
        page.evaluate("data => iceBoatLab.importData(data)", snapshot)
        restored = data()
        assert restored["routes"] == snapshot["routes"]
        assert restored["curves"] == snapshot["curves"]

        # The last segment can return to the start. Launching a new run must
        # select the route's first branch, even if the saved boat was near the end.
        long_route = {
            **snapshot,
            "tiles": [],
            "curves": [{"points": [
                {"x": 0, "z": 0}, {"x": 30, "z": 0},
                {"x": 70, "z": 0}, {"x": 100, "z": 0},
            ], "width": 16, "type": "blue"}],
            "routes": [
                {"points": [{"x": 0, "z": 0}, {"x": 30, "z": 0}, {"x": 70, "z": 0}, {"x": 100, "z": 0}]},
                {"points": [{"x": 100, "z": 0}, {"x": 200, "z": 150}, {"x": -100, "z": 320}, {"x": 0, "z": 0}]},
            ],
            "routeSpeed": 1.2,
            "spawn": {"x": 0, "z": 0, "yaw": -90},
            "boat": {"x": 0, "z": 1, "vx": 0, "vz": 0, "yaw": 0, "omega": 0, "tick": 0, "friction": .989},
        }
        page.evaluate("data => iceBoatLab.importData(data)", long_route)
        page.locator("#auto-run").click()
        view = page.evaluate("iceBoatLab.getView()")
        assert view["route"]["progress"] < 1, view
        assert view["route"]["length"] > 500, view
        # The final tangent plane also passes through the early straight.
        # Approaching 90 blocks of a much longer route must keep the run active.
        for _ in range(300):
            view = page.evaluate("iceBoatLab.getView()")
            if view["route"]["progress"] >= 90:
                break
            page.evaluate("iceBoatLab.autoTick()")
        view = page.evaluate("iceBoatLab.getView()")
        assert view["playing"] and 90 <= view["route"]["progress"] < view["route"]["length"] / 2, view

        wide_curve = {
            **snapshot,
            "tiles": [],
            "curves": [{"points": [
                {"x": 0, "z": 0}, {"x": 333, "z": 0},
                {"x": 667, "z": 0}, {"x": 1000, "z": 0},
            ], "width": 256, "type": "blue"}],
            "routes": [],
            "viewport": {"x": 500, "z": 0, "scale": 1, "rotation": 0},
        }
        page.evaluate("data => iceBoatLab.importData(data)", wide_curve)
        assert page.evaluate("iceBoatLab.getView().camera.scale") == 1
        assert page.evaluate("iceBoatLab.terrainAt(500, 127)") == "blue"
        assert page.evaluate("iceBoatLab.terrainAt(500, 128)") == "ground"
        assert data()["curves"][0]["width"] == 256
        page.mouse.move(*xy(0, 0))
        page.mouse.wheel(0, 600)
        assert page.evaluate("iceBoatLab.getView().camera.scale") < 1
        page.mouse.wheel(0, -6000)
        assert page.evaluate("iceBoatLab.getView().camera.scale") > 128
        assert not errors, errors
    print("pen and completion regression: ok")


if __name__ == "__main__":
    run()
