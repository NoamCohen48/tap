"""When the watch after an input stops, on a clock the test moves."""

from __future__ import annotations

from tap_agent.after_input import CHANGING, LOADING, SPINNER_STILL, UNCHANGED, Look, watch
from tap_e2e._proto import screen_snapshot
from tap_e2e._gen import device_pb2 as pb

PAGE = Look(("save", "cancel"), ("title",))


class Screen:
    """Frames by the time they appear; each look costs 50 ms."""

    def __init__(self, *frames: tuple[float, Look | None]):
        self.frames, self.now = frames, 0.0

    def look(self) -> Look | None:
        self.now += 0.05
        return next(frame for since, frame in reversed(self.frames) if self.now >= since)

    def sleep(self, seconds: float) -> None:
        self.now += seconds

    def effect(self, before: Look = PAGE):
        return watch(before, self.look, clock=lambda: self.now, sleep=self.sleep)


def test_a_new_page_is_reported_soon_after_it_stops_moving():
    effect = Screen((0, PAGE), (0.2, Look(("half",), ())), (0.4, Look(("done",), ()))).effect()
    assert effect.kind == "changed" and 0.55 <= effect.seconds < 0.8


def test_nothing_changed_is_reported_after_the_longest_an_effect_may_take():
    effect = Screen((0, PAGE)).effect()
    assert effect.kind == "none" and UNCHANGED <= effect.seconds < UNCHANGED + 0.15


def test_a_clock_does_not_end_the_watch_before_a_slow_page_opens():
    ticked = Look(PAGE.controls, ("title 2",))
    effect = Screen((0, PAGE), (0.1, ticked), (0.6, Look(("new",), ()))).effect()
    assert effect.kind == "changed" and effect.seconds > 0.6
    assert Screen((0, PAGE), (0.1, ticked)).effect().kind == "text"


def test_an_empty_page_is_waited_for_and_then_said_to_be_loading():
    page = Look((), ())
    assert Screen((0, page), (2.0, Look(("list",), ()))).effect().kind == "changed"
    effect = Screen((0, page)).effect()
    assert effect.kind == "loading" and effect.seconds >= LOADING


def test_a_progress_bar_is_given_longer_and_reported_but_not_waited_out():
    loading = Look(("back",), (), spinners=1)
    effect = Screen((0, loading), (0.5, Look(("list",), ()))).effect()
    assert (effect.kind, effect.spinner) == ("changed", False) and effect.seconds < 1
    effect = Screen((0, loading)).effect()
    assert (effect.kind, effect.spinner) == ("changed", True) and SPINNER_STILL <= effect.seconds < 1


def test_a_screen_that_never_holds_still_is_changing():
    screen = Screen(*((i * 0.1, Look((f"frame {i}",), ())) for i in range(60)))
    effect = screen.effect()
    assert effect.kind == "changing" and CHANGING <= effect.seconds < CHANGING + 0.2
    assert Screen((0, None)).effect().kind == "changing"


def test_a_look_ignores_the_status_bar_and_the_keys_of_the_keyboard():
    def look(*nodes):
        return Look.of(screen_snapshot(pb.ScreenSnapshotResponse(nodes=nodes)))

    button = pb.ScreenNode(class_name="android.widget.Button", text="OK", interactive=True, window_kind=pb.WINDOW_KIND_APPLICATION)
    bar = pb.ScreenNode(text="12:01", window_kind=pb.WINDOW_KIND_STATUS_BAR)
    key = pb.ScreenNode(text="q", interactive=True, window_kind=pb.WINDOW_KIND_INPUT_METHOD)
    assert look(button) == look(button, bar)
    assert look(button, key).controls == look(button).controls
    assert look(button, key) == look(button, key, key) != look(button)
    assert look(button, pb.ScreenNode(class_name="android.widget.ProgressBar")).spinners == 1


def test_a_caller_that_checks_the_next_screen_itself_gets_the_first_change():
    frames = (0, PAGE), (0.2, Look(("half",), ())), (0.4, Look(("done",), ()))
    screen = Screen(*frames)
    effect = watch(PAGE, screen.look, controls_still=0, clock=lambda: screen.now, sleep=screen.sleep)
    assert effect.kind == "changed" and effect.seconds < 0.4 < Screen(*frames).effect().seconds
    screen = Screen((0, PAGE))
    assert watch(PAGE, screen.look, controls_still=0, clock=lambda: screen.now, sleep=screen.sleep).kind == "none"


def test_a_switch_that_moves_late_is_a_change_and_not_nothing():
    effect = Screen((0, PAGE), (1.9, Look(("saved", "cancel"), ("title",)))).effect()
    assert effect.kind == "changed" and 1.9 < effect.seconds < 2.3


def test_a_page_that_slides_in_is_not_still_though_it_is_reported_in_one_place():
    sliding = Look(("done",), (), moving=True)
    effect = Screen((0, PAGE), (0.2, sliding), (0.7, Look(("done",), ()))).effect()
    assert effect.kind == "changed" and 0.8 <= effect.seconds < 1.1
    page = screen_snapshot(pb.ScreenSnapshotResponse(front=pb.FrontWindow(package_name="p", moving=True)))
    assert Look.of(page).moving and not Look.of(screen_snapshot(pb.ScreenSnapshotResponse())).moving
