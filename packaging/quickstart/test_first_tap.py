from tap_e2e import res, text


def test_taps_a_button(tap_device):
    app = tap_device.app("io.github.noamcohen48.tap.fixture")
    app.cold_launch()
    app.wait(res("view_button")).one().tap()
    app.wait(text("View tapped")).visible()
