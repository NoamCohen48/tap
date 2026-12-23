"""The crawler's choices, on an app in memory."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field, replace

import pytest
from tap_e2e import Selector, TapError, text
from tap_e2e.proto import app_map_pb2 as app_map
from tap_explorer.crawler.controls import Control, Field, Unopened, View
from tap_explorer.crawler.loop import (
    COVERED,
    MENU,
    NUMBERS_TRIED,
    PAGES,
    Covered,
    Crawl,
    NotKnown,
    NotSent,
    Permission,
    Result,
    Seen,
)
from tap_explorer.crawler.rules import Rules

HELD = Unopened(app_map.UNOPENED_REASON_HELD, "it deletes something: “delete”")


@dataclass
class Page:
    """One screen of the app: where each control leads, or what tapping it does."""

    controls: dict[str, str | Callable[[], None]] = field(default_factory=dict)
    held: tuple[str, ...] = ()
    rows: tuple[str, ...] = ()
    fields: tuple[str, ...] = ()
    needs: str = ""
    """This control does nothing until the first field has a value."""
    below: dict[str, str] = field(default_factory=dict)
    """Controls that show after one scroll."""
    says: str = ""
    small: bool = False
    long: dict[str, str | Callable[[], None]] = field(default_factory=dict)
    """What a long press of a control does."""
    icons: tuple[str, ...] = ()
    """Controls whose long press is only worth a try when a tap does nothing."""
    tabs: tuple[str, ...] = ()
    """Rows of a second kind."""
    choices: tuple[str, ...] = ()
    """The options of a dialog; the first one is on when it opens."""


class App:
    """Implements `Phone` over pages; "" is outside the app."""

    def __init__(self, pages: dict[str, Page]) -> None:
        self.pages = pages
        self.path = [""]
        self.pressed: list[str] = []
        self.values: dict[str, str] = {}
        self.scrolled = False
        self.chosen = ""
        self.death: str | None = None
        self.prompt = False
        self.answers: list[bool] = []
        self.other = "com.other"
        """The app that shows when this one does not."""

    @property
    def page(self) -> Page:
        return self.pages[self.path[-1]]

    def look(self) -> Seen:
        if self.prompt or not self.path[-1]:
            return Seen("", other_app=self.other)
        shown = [*self.page.controls, *(self.page.below if self.scrolled else ())]
        return Seen(
            self.path[-1],
            View(
                controls=tuple(
                    Control(
                        name,
                        name,
                        text(name),
                        HELD if name in self.page.held else None,
                        "rows"
                        if name in self.page.rows
                        else "tabs"
                        if name in self.page.tabs
                        else "",
                        turns_page=name == "Next",
                        number=name.isdigit(),
                        choice=name in self.page.choices,
                        chosen=name == self.chosen,
                        confirms=name == "OK",
                    )
                    for name in (*shown, *self.page.held)
                )
                + tuple(
                    Control(
                        f"long {name}",
                        f"{name} (long press)",
                        text(name),
                        held_down=True,
                        instead_of=name if name in self.page.icons else "",
                    )
                    for name in self.page.long
                ),
                fields=tuple(
                    Field(
                        name,
                        name,
                        text(name),
                        empty=name not in self.values,
                        password=name == "Password",
                        names=(name,),
                    )
                    for name in self.page.fields
                ),
                scrollable=text("list") if self.page.below else None,
                says=(self.page.says,),
                small=self.page.small,
            ),
        )

    def go(self, to: str) -> None:
        self.path.append(to)
        self.scrolled = False
        self.chosen = next(iter(self.page.choices), "")

    def start(self) -> None:
        self.path = [""]
        self.values.clear()
        self.go("home")

    def back(self) -> None:
        if len(self.path) > 1:
            self.path.pop()
        self.scrolled = False

    def tap(self, target: Selector) -> None:
        name = target.to_proto().node.match.value
        self.pressed.append(name)
        if name == self.page.needs and self.page.fields[0] not in self.values:
            return
        if name in self.page.choices:
            self.chosen = name
        self.follow({**self.page.controls, **self.page.below}[name])

    def long_press(self, target: Selector) -> None:
        name = target.to_proto().node.match.value
        self.pressed.append(f"long {name}")
        self.follow(self.page.long[name])

    def follow(self, to: str | Callable[[], None]) -> None:
        if callable(to):
            to()
        elif to:
            self.go(to)

    def fill(self, target: Selector, value: str, sensitive: bool) -> None:
        self.values[target.to_proto().node.match.value] = value

    def scroll(self, target: Selector) -> bool:
        self.scrolled = True
        return False

    def answer_permission(self, allow: bool) -> Permission | None:
        shown, self.prompt = self.prompt, False
        if not shown:
            return None
        self.answers.append(allow)
        return Permission("Allow Shop to take pictures?", allow)

    def crash(self) -> str | None:
        death, self.death = self.death, None
        return death


def walk(app: App, rules: Rules = Rules(), inputs: int = 200) -> Result:
    clock = iter(range(1_000_000))
    return Crawl(app, rules, inputs, 10_000, now=lambda: next(clock)).run()


def reasons(result: Result) -> dict[str, app_map.UnopenedReason]:
    return {
        name: why.reason
        for screen in result.screens
        for name, why in screen.left_alone()
    }


def test_opens_every_screen_and_says_when_nothing_is_left() -> None:
    app = App(
        {
            "home": Page({"Shop": "shop", "Help": "help"}),
            "shop": Page({"Product": "product", "Offers": "offers"}),
            "product": Page({"Reviews": "reviews"}),
            "offers": Page(),
            "reviews": Page(),
            "help": Page(),
        }
    )

    result = walk(app)

    assert {screen.id for screen in result.screens} == set(app.pages)
    assert result.ended == "nothing is left to try"
    assert not reasons(result)
    assert not result.failed


def test_never_presses_what_is_held_and_reports_it() -> None:
    app = App({"home": Page({"Shop": "shop"}, held=("Delete",)), "shop": Page()})

    result = walk(app)

    assert "Delete" not in app.pressed
    assert reasons(result) == {"Delete": app_map.UNOPENED_REASON_HELD}


def test_a_button_that_is_harmless_at_first_is_not_pressed_when_it_deletes() -> None:
    """The same key: the button of a dialog keeps its id whatever it says."""
    app = App({"home": Page({"OK": "goal"}), "goal": Page()})
    look = app.look

    def look_again() -> Seen:
        now = look()
        if now.screen_id != "home" or not app.pressed:
            return now
        controls = tuple(replace(c, held=HELD) for c in now.view.controls)
        return replace(now, view=replace(now.view, controls=controls))

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["goal"].controls |= {"Bad": dies, "Worse": dies}
    app.look = look_again
    result = walk(app)
    assert app.pressed == ["OK", "Bad"]
    assert reasons(result)["Worse"] == app_map.UNOPENED_REASON_NOT_REACHED


def test_leaves_rows_that_bring_nothing_new() -> None:
    rows = tuple(f"Row {number}" for number in range(30))
    app = App(
        {"home": Page(dict.fromkeys(rows, "detail"), rows=rows), "detail": Page()}
    )

    result = walk(app)

    assert app.pressed == ["Row 0", "Row 1", "Row 2"]
    assert result.ended == "nothing is left to try"
    (left,) = result.screens[0].left_alone()
    assert left == ("Row 3", Unopened(app_map.UNOPENED_REASON_ALIKE, "26 more"))


def test_fills_a_form_before_it_goes_on() -> None:
    app = App(
        {
            "home": Page({"Next": "done"}, fields=("Email",), needs="Next"),
            "done": Page(),
        }
    )

    result = walk(app)

    assert app.values["Email"] == "tap@example.com" or "done" in app.path
    assert len(result.screens) == 2


def test_the_owners_value_is_used_and_a_password_is_never_made_up() -> None:
    page = Page({"Next": "done"}, fields=("Password",), needs="Next")
    app = App({"home": page, "done": Page()})

    assert reasons(walk(app)) == {"Password": app_map.UNOPENED_REASON_NEEDS_INPUT}
    assert len(walk(app, Rules(fields={"password": "secret"})).screens) == 2


def test_long_presses_after_the_taps_of_a_screen() -> None:
    app = App(
        {
            "home": Page({"Run": "run", "Help": ""}, long={"Run": "edit"}),
            "run": Page(),
            "edit": Page(),
        }
    )

    result = walk(app)

    assert {screen.id for screen in result.screens} == set(app.pages)
    assert app.pressed == ["Run", "Help", "long Run"]


def test_a_long_press_that_just_came_into_sight_waits_for_the_other_taps() -> None:
    def more() -> None:
        app.pages["home"].controls["Row"] = ""
        app.pages["home"].long["Row"] = ""

    app = App({"home": Page({"More": more, "Help": ""})})

    walk(app)

    assert app.pressed == ["More", "Row", "Help", "long Row"]


@pytest.mark.parametrize("leads", ["", "menu"])
def test_an_icon_is_long_pressed_only_when_a_tap_does_nothing(leads: str) -> None:
    app = App(
        {
            "home": Page({"Stop": leads}, long={"Stop": "stopped"}, icons=("Stop",)),
            "menu": Page(),
            "stopped": Page(),
        }
    )

    result = walk(app)

    assert ("long Stop" in app.pressed) == (not leads)
    assert not reasons(result)


def test_confirms_a_dialog_with_each_choice_that_does_something_else() -> None:
    made: list[str] = []

    def make() -> None:
        made.append(app.chosen)
        app.values.clear()
        app.go({"Text": "note", "List": "list"}.get(app.chosen, "note"))

    kinds = ("Text", "List", "Third", "Fourth", "Fifth")
    app = App(
        {
            "home": Page({"New": "new"}),
            "new": Page(
                {**dict.fromkeys(kinds, ""), "Cancel": "home", "OK": make},
                choices=kinds,
                fields=("Name",),
                needs="OK",
                small=True,
            ),
            "note": Page(),
            "list": Page({"Add": "add"}),
            "add": Page(),
        }
    )

    result = walk(app)

    assert {screen.id for screen in result.screens} == set(app.pages)
    assert made == ["Text", "List", "Third", "Fourth"], "until nothing new comes of it"
    assert result.ended == "nothing is left to try"


def test_types_another_name_the_next_time() -> None:
    """An app may refuse a second note of the same name."""
    names: list[str] = []

    def save() -> None:
        if app.values["Name"] not in names:
            names.append(app.values["Name"])
            app.go("home" if len(names) == 1 else "two")
        app.values.clear()

    app = App(
        {
            "home": Page({"New": "new"}),
            "new": Page({"Cancel": "home", "OK": save}, fields=("Name",), small=True),
            "two": Page(),
        }
    )
    app.pages["new"].controls = {
        "Text": "",
        "List": "",
        **app.pages["new"].controls,
    }
    app.pages["new"].choices = ("Text", "List")

    result = walk(app)

    assert names == ["Tap test", "Tap test 2"]
    assert "two" in {screen.id for screen in result.screens}


def test_scrolls_to_controls_below() -> None:
    app = App({"home": Page({"A": ""}, below={"Last": "last"}), "last": Page()})

    result = walk(app)

    assert {screen.id for screen in result.screens} == {"home", "last"}


def test_a_screen_that_becomes_another_one_further_down_is_not_scrolled_again() -> None:
    """As an article whose title scrolls away: it can never be scrolled to its end."""
    pages = {name: Page() for name in ("article", "further", "menu", "one", "two")}
    app = App({"home": Page({"Article": "article", "Menu": "menu"}), **pages})
    app.pages["article"].below = {"Links": ""}
    look, scroll = app.look, app.scroll

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    def further(target: Selector) -> bool:
        scroll(target)
        app.path[-1] = "further"
        return True

    app.scroll = further
    app.pages["menu"].controls |= {"Bad": dies, "One": "one", "Two": "two"}
    once: list[str] = []

    def shows_once() -> Seen:
        """With a control that is there only the first time."""
        seen = look()
        if seen.screen_id != "article":
            return seen
        view = seen.view
        if once:
            view = replace(
                view, controls=tuple(c for c in view.controls if c.name != "Later")
            )
        once.append("article")
        return replace(seen, view=view)

    app.pages["article"].controls = {"Links": "", "Later": ""}
    app.look = shows_once
    result = walk(app, inputs=40)
    assert {screen.id for screen in result.screens} == set(app.pages)
    assert result.ended == "nothing is left to try"


def test_goes_on_after_a_crash() -> None:
    app = App({"home": Page({"Broken": lambda: None, "Shop": "shop"}), "shop": Page()})

    def break_it() -> None:
        app.death = "java.lang.IllegalStateException: broken"
        app.path = [""]

    app.pages["home"].controls["Broken"] = break_it

    result = walk(app)

    assert result.crashes == ["Broken: java.lang.IllegalStateException: broken"]
    assert app.pressed.count("Broken") == 1
    assert reasons(result) == {"Broken": app_map.UNOPENED_REASON_FAILED}
    assert len(result.screens) == 2


def test_an_input_that_may_have_been_made_is_not_made_again() -> None:
    app = App({"home": Page({"Lost": lambda: None, "Shop": "shop"}), "shop": Page()})

    def lose_it() -> None:
        raise NotKnown("DEVICE_DISCONNECTED")

    app.pages["home"].controls["Lost"] = lose_it

    result = walk(app)

    assert app.pressed.count("Lost") == 1
    assert reasons(result) == {"Lost": app_map.UNOPENED_REASON_FAILED}
    assert len(result.screens) == 2


def test_a_refused_tap_is_reported_with_the_reason() -> None:
    app = App({"home": Page({"Covered": lambda: None})})

    def refuse() -> None:
        raise NotSent("NOT_INTERACTABLE/OBSCURED")

    app.pages["home"].controls["Covered"] = refuse

    (screen,) = walk(app).screens

    assert screen.left_alone() == [
        (
            "Covered",
            Unopened(app_map.UNOPENED_REASON_FAILED, "NOT_INTERACTABLE/OBSCURED"),
        )
    ]


@pytest.mark.parametrize("allow", [True, False])
def test_comes_back_from_another_app_and_answers_a_permission(allow: bool) -> None:
    app = App({"": Page(), "home": Page({"Web": "", "Camera": lambda: None})})

    def leave() -> None:
        app.path.append("")

    def ask() -> None:
        app.prompt = True

    app.pages["home"].controls = {"Web": leave, "Camera": ask, "Shop": "shop"}
    app.pages["shop"] = Page()

    result = walk(app, Rules(allow_permissions=allow))

    assert app.answers == [allow]
    assert result.permissions == [Permission("Allow Shop to take pictures?", allow)]
    assert len(result.screens) == 2


def test_finds_the_way_through_a_permission_dialog_again() -> None:
    """The dialog shows once. What the screen behind it opens needs a second visit."""
    app = App(
        {
            "home": Page(),
            "scan": Page({"By hand": "form", "From a file": "file"}),
            "form": Page(),
            "file": Page(),
        }
    )

    def add() -> None:
        app.prompt = not app.answers
        app.go("scan")

    def back_home() -> None:
        app.path = ["", "home"]

    app.pages["home"].controls = {"Add": add}
    app.pages["scan"].controls = {"Done": back_home, **app.pages["scan"].controls}

    result = walk(app)

    assert {screen.id for screen in result.screens} == {"home", "scan", "form", "file"}
    assert result.ended == "nothing is left to try"
    assert not reasons(result)


def test_a_way_through_another_app_is_not_taken_for_one() -> None:
    app = App({"": Page(), "home": Page(), "shop": Page({"Web": lambda: None})})
    app.pages["home"].controls = {"Shop": "shop"}

    def leave() -> None:
        app.path = ["", "home", ""]

    app.pages["shop"].controls["Web"] = leave

    (shop,) = [screen for screen in walk(app).screens if screen.id == "shop"]

    assert "Web" not in shop.ways


def introduction(app: App, pages: int, again: bool = False) -> None:
    """The first screen shows this many pages before it leads on; ``again`` after every start."""
    home, start = app.pages["home"], app.start

    def turn() -> None:
        at = int(home.says) + 1
        if at < pages:
            home.says = str(at)
        else:
            app.go("main")

    def begin() -> None:
        if again:
            home.says = "0"
        start()

    home.says = "0"
    home.controls["Next"] = turn
    app.start = begin


def test_presses_next_until_the_introduction_is_over() -> None:
    app = App({"home": Page(), "main": Page({"Help": "help"}), "help": Page()})
    introduction(app, pages=4)
    result = walk(app)
    assert {screen.id for screen in result.screens} == {"home", "main", "help"}
    assert app.pressed.count("Next") == 4


def test_finds_the_way_through_an_introduction_that_shows_at_every_start() -> None:
    app = App(
        {
            "home": Page(),
            "main": Page({"Leave": "", "Help": "help"}),
            "help": Page(),
        }
    )
    introduction(app, pages=3, again=True)

    def leave() -> None:
        app.path = [""]

    app.pages["main"].controls["Leave"] = leave
    app.back = leave
    result = walk(app)
    assert {screen.id for screen in result.screens} == {"home", "main", "help"}


def test_a_next_that_never_ends_is_left_at_last() -> None:
    app = App({"home": Page({"Help": "help"}), "main": Page(), "help": Page()})
    introduction(app, pages=1000)
    result = walk(app)
    assert {screen.id for screen in result.screens} == {"home", "help"}
    assert app.pressed.count("Next") == PAGES


def test_a_next_that_changes_nothing_is_pressed_once() -> None:
    app = App({"home": Page({"Next": lambda: None})})
    walk(app)
    assert app.pressed == ["Next"]


def drawer(app: App, items: dict[str, str]) -> None:
    """The home screen gets a menu that covers its other controls; an item without a page closes it."""
    home, start, go, tap = app.pages["home"], app.start, app.go, app.tap
    behind = {name for name in home.controls}

    def close() -> None:
        for name in items:
            home.controls.pop(name, None)

    def opens() -> None:
        home.controls |= {name: (to or close) for name, to in items.items()}

    def begin() -> None:
        close()
        start()

    def leave(to: str) -> None:
        close()
        go(to)

    def touch(target: Selector) -> None:
        name = target.to_proto().node.match.value
        if app.path[-1] == "home" and items.keys() & {*home.controls, *home.held} and name in behind:
            app.pressed.append(f"behind: {name}")
            raise Covered("NOT_INTERACTABLE/OBSCURED")
        tap(target)

    home.controls["Menu"] = opens
    app.start, app.go, app.tap = begin, leave, touch


def test_opens_a_drawer_again_for_each_of_its_items() -> None:
    items = {"Same": "", "Calendar": "calendar", "Settings": "settings", "Help": "help"}
    app = App(
        {
            "home": Page({"Menu": "", "Add": "add"}),
            "add": Page(),
            "calendar": Page({"Day": "day"}),
            **{name: Page() for name in ("settings", "help", "day")},
        }
    )
    drawer(app, items)
    result = walk(app)
    assert {screen.id for screen in result.screens} == set(app.pages)
    assert result.ended == "nothing is left to try"
    assert not reasons(result)


def test_goes_through_a_drawer_to_a_screen_that_is_not_finished() -> None:
    app = App(
        {
            "home": Page(),
            "calendar": Page({"Bad": "", "Worse": "", "Day": "day"}),
            "day": Page(),
        }
    )

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["calendar"].controls |= {"Bad": dies, "Worse": dies}
    drawer(app, {"Calendar": "calendar"})
    assert {screen.id for screen in walk(app).screens} == set(app.pages)


def test_a_drawer_that_was_opened_only_as_a_way_is_opened_again() -> None:
    """The home screen looks different once it has a note, and the drawer is known from the first one."""
    items = {"Settings": "settings", "Help": "help"}
    app = App(
        {
            "home": Page({**items, "Menu": "menu", "Add": ""}),
            "menu": Page(dict(items)),
            "notes": Page(),
            **{name: Page({"Menu": "menu"}) for name in items.values()},
            "deep": Page(),
        }
    )
    start = app.start
    notes = app.pages["notes"]
    added: list[str] = []

    def begin() -> None:
        start()
        if added:
            notes.controls = {"Menu": opens}
            app.path[-1] = "notes"

    def opens() -> None:
        notes.controls = {"Menu": opens, **items}

    def add() -> None:
        added.append("a note")
        begin()

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["home"].controls["Add"] = add
    # Each crash makes it look for the way again.
    app.pages["settings"].controls |= {**{f"Bad {n}": dies for n in range(6)}, "Deep": "deep"}
    app.start = begin
    result = walk(app)
    assert "deep" in {screen.id for screen in result.screens}


def test_a_drawer_that_becomes_a_screen_of_its_own_is_not_opened_forever() -> None:
    app = App(
        {
            "home": Page({"Menu": "", "Add": "add"}),
            "add": Page(),
            "menu": Page({"Saved": "home", "Lists": "home"}),
        }
    )
    home = app.pages["home"]

    def opens() -> None:
        home.controls = {"Menu": "menu", "Saved": "", "Lists": "", "Add": "add"}
        app.scrolled = False

    def closes() -> None:
        home.controls = {"Menu": "menu", "Add": "add"}

    home.controls["Menu"] = opens
    tap = app.tap

    def touch(target: Selector) -> None:
        tap(target)
        if app.pressed[-1] == "Saved":
            closes()

    app.tap = touch
    result = walk(app)
    assert result.ended == "nothing is left to try"
    assert app.pressed.count("Menu") <= 4


def test_a_drawer_that_opens_as_one_screen_or_another_is_found_again() -> None:
    """The same open drawer counts as a screen of its own only sometimes."""
    app = App(
        {
            "home": Page({"Menu": "", "Add": "add"}),
            "add": Page(),
            "menu": Page({"Bad": "", "Worse": "", "Settings": "settings"}),
            "settings": Page(),
        }
    )
    times: list[str] = []

    def opens() -> None:
        times.append("Menu")
        if len(times) % 2:
            app.go("menu")

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["home"].controls["Menu"] = opens
    app.pages["menu"].controls |= {"Bad": dies, "Worse": dies}
    assert {screen.id for screen in walk(app).screens} == set(app.pages)


def test_a_control_that_was_given_up_is_pressed_when_it_shows_after_all() -> None:
    app = App({"home": Page(), "offer": Page(), "shop": Page()})
    home = app.pages["home"]

    def hide() -> None:
        home.controls.pop("Offer", None)

    def go_home() -> None:
        app.path = ["", "home"]

    def back_with_the_offer() -> None:
        home.controls["Offer"] = "offer"
        go_home()

    home.controls = {"Tip": hide, "Offer": "offer", "Shop": "shop"}
    app.pages["shop"].controls = {
        **{name: go_home for name in ("Cancel", "Later", "Skip")},
        "Done": back_with_the_offer,
    }
    result = walk(app)
    assert {screen.id for screen in result.screens} == set(app.pages)
    assert not reasons(result)


def test_a_screen_that_a_control_led_to_only_once_is_not_sought_forever() -> None:
    app = App(
        {
            "home": Page({"Menu": ""}),
            "menu": Page({"Bad": "", "Settings": "settings"}),
            "settings": Page(),
        }
    )

    def opens() -> None:
        if app.pressed.count("Menu") == 1:
            app.go("menu")

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["home"].controls["Menu"] = opens
    app.pages["menu"].controls["Bad"] = dies
    result = walk(app)
    assert result.ended == "the screens that are left cannot be reached again"
    assert app.pressed.count("Menu") <= 8


def test_a_control_that_shows_only_once_is_not_sought_forever() -> None:
    app = App({"home": Page(), "offer": Page()})
    home = app.pages["home"]

    def show_offers() -> None:
        home.controls |= {"Later": hide, "Offer": "offer"}
        home.controls["Menu"] = ""

    def hide() -> None:
        del home.controls["Later"], home.controls["Offer"]

    home.controls["Menu"] = show_offers
    result = walk(app)
    assert reasons(result)["Offer"] == app_map.UNOPENED_REASON_FAILED
    assert app.pressed.count("Menu") <= 5


def test_what_a_drawer_covers_is_pressed_later() -> None:
    buttons = {name: name.lower() for name in ("Add", "Edit", "Find")}
    app = App(
        {
            "home": Page({"Menu": "", **buttons}),
            **{name: Page() for name in buttons.values()},
        }
    )
    home = app.pages["home"]
    drawer(app, {"Lock": ""})
    opens, begin = home.controls["Menu"], app.start

    def open_with_a_held_item() -> None:
        opens()
        del home.controls["Lock"]
        home.held = ("Lock",)

    def start() -> None:
        begin()
        home.controls["Menu"], home.held = open_with_a_held_item, ()

    app.start = start
    result = walk(app)
    assert {screen.id for screen in result.screens} == set(app.pages)
    # What one refusal says of the drawer holds for all that was there before it.
    assert sum("behind" in name for name in app.pressed) == 1


def test_what_a_drawer_covers_is_known_when_it_opens_on_the_way() -> None:
    """Here the open drawer is a screen of its own, and shows the buttons under it."""
    under = ("Add", "Edit", "Find", "Save")
    app = App(
        {
            "home": Page({"Bad": "", "Menu": "menu"}),
            "menu": Page({name: "" for name in under}, held=("Lock",)),
        }
    )
    home = app.pages["home"]
    home.controls |= dict.fromkeys(under, "")
    tap = app.tap

    def covered(target: Selector) -> None:
        name = target.to_proto().node.match.value
        if app.path[-1] == "menu":
            app.pressed.append(f"behind: {name}")
            raise Covered("NOT_INTERACTABLE/OBSCURED")
        tap(target)

    app.tap = covered
    walk(app)
    assert sum("behind" in name for name in app.pressed) <= COVERED


def test_what_is_always_covered_is_left_alone_with_the_reason() -> None:
    app = App({"home": Page({"Add": "add"}), "add": Page()})

    def covered(target: Selector) -> None:
        app.pressed.append("Add")
        raise Covered("NOT_INTERACTABLE/OBSCURED")

    app.tap = covered
    result = walk(app)
    assert reasons(result) == {"Add": app_map.UNOPENED_REASON_FAILED}
    assert len(app.pressed) == COVERED


def test_the_switches_of_a_settings_page_do_not_use_up_the_rows_before_it() -> None:
    pages = {name: Page() for name in ("sound", "last")}
    rows = {"Display": "", "Sound": "sound", "Last": "last"}
    switches = {f"Switch {n}": "" for n in range(6)}
    home = Page(dict(rows), rows=(*rows, *switches))
    app = App({"home": home, **pages})
    start = app.start

    def display() -> None:
        home.controls = dict(switches)

    def begin() -> None:
        home.controls = {**rows, "Display": display}
        start()

    app.start = begin
    result = walk(app)
    assert {screen.id for screen in result.screens} == {"home", "sound", "last"}
    assert sum("Switch" in name for name in app.pressed) == 2


def test_headings_that_unfold_are_all_pressed() -> None:
    """Each shows one more row of the page, and that is not most of what shows. The switch that comes
    first looks like one above the headings, and then both have other keys."""
    headings = tuple(f"Heading {n}" for n in range(1, 6))
    home = Page(dict.fromkeys(headings, ""), rows=headings)

    def unfold(heading: str) -> Callable[[], None]:
        def tap() -> None:
            rows = list(home.controls.items())
            at = [name for name, _ in rows].index(heading) + 1
            under = f"Under {heading}"
            if under not in home.controls:
                home.controls = dict([*rows[:at], (under, f"page {heading}"), *rows[at:]])

        return tap

    home.controls = {heading: unfold(heading) for heading in headings}
    app = App({"home": home, **{f"page {heading}": Page() for heading in headings}})
    look = app.look

    def with_switches() -> Seen:
        seen = look()
        if seen.screen_id != "home":
            return seen
        above, shown = [], []
        for control in seen.view.controls:
            shown.append(control)
            if control.name in headings:
                switch = Control(f"switch {control.name}", "a switch", None, HELD)
                if f"Under {control.name}" in home.controls:
                    switch = replace(switch, key=f"{switch.key}, one of two")
                    shown.append(switch)
                above.append(switch)
        return replace(seen, view=replace(seen.view, controls=(*above, *shown)))

    app.look = with_switches

    result = walk(app)

    assert {screen.id for screen in result.screens} == set(app.pages)


def test_rows_that_change_what_is_above_them_do_not_unfold() -> None:
    """Choosing one shows a button for all that are chosen, another one each time."""
    rows = tuple(f"Note {n}" for n in range(6))
    home = Page(rows=rows)

    def choose() -> None:
        chosen = sum("Note" in name for name in app.pressed)
        home.controls = {f"{chosen} chosen": "", **dict.fromkeys(rows, choose)}

    home.controls = dict.fromkeys(rows, choose)
    app = App({"home": home})
    walk(app)

    assert sum("Note" in name for name in app.pressed) == 2


def test_a_heading_that_unfolds_below_the_edge_does_not_use_up_the_others() -> None:
    """The last row that shows: nothing changes until the list is scrolled."""
    nothing = dict.fromkeys(("Sound", "Display"), lambda: None)
    rows = (*nothing, "Reminders")
    home = Page(dict(nothing), rows=rows, below={"Reminders": "reminders"})
    # Rows of another kind may come after it, as the tabs of a bar do.
    home.controls |= {"Tab 1": "", "Tab 2": ""}
    home.tabs = ("Tab 1", "Tab 2")
    app = App({"home": home, "reminders": Page()})

    assert {screen.id for screen in walk(app).screens} == {"home", "reminders"}


def test_rows_that_lead_to_different_known_screens_are_a_menu() -> None:
    """Other apps are different places too: the browser, the mail app."""

    def leave(package: str) -> Callable[[], None]:
        def tap() -> None:
            app.path.append("")
            app.other = package

        return tap

    known = {"Archive": "archive", "Tags": "tags", "Help": "help"}
    rows = {
        **known,
        "Website": leave("com.browser"),
        "Mail": leave("com.mail"),
        "Rate": leave("com.browser"),
        "Reminders": "reminders",
    }
    app = App(
        {
            "home": Page({"Start": "start"}),
            "start": Page({**{f"To {n}": to for n, to in known.items()}, "More": "more"}),
            "more": Page(rows, rows=tuple(rows)),
            **{to: Page() for to in (*known.values(), "reminders")},
        }
    )

    assert "reminders" in {screen.id for screen in walk(app).screens}


def test_rows_further_down_a_page_do_not_use_up_the_rows_before_it() -> None:
    rows = {"Display": "", "Sound": "sound", "Last": "last"}
    switches = {f"Switch {n}": "" for n in range(4)}
    below = {f"Lower switch {n}": "" for n in range(4)}
    home = Page(dict(rows), rows=(*rows, *switches, *below))
    app = App({"home": home, "sound": Page(), "last": Page()})
    start = app.start

    def display() -> None:
        home.controls, home.below = dict(switches), dict(below)
        # The last one is still in sight after the scroll.
        app.scrolled = False

    def begin() -> None:
        home.controls, home.below = {**rows, "Display": display}, {}
        start()

    app.start = begin
    assert {screen.id for screen in walk(app).screens} == {"home", "sound", "last"}
    assert sum("witch" in name for name in app.pressed) == 2


def test_a_row_that_a_form_added_is_one_of_the_rows_around_it() -> None:
    rows = tuple(f"Note {n}" for n in range(3))
    home = Page({**dict.fromkeys(rows, ""), "Add": "add"}, rows=(*rows, "New note"))
    app = App({"home": home, "add": Page({"Save": "home"})})

    def save() -> None:
        home.controls["New note"] = ""
        app.go("home")

    app.pages["add"].controls["Save"] = save
    walk(app)
    assert sum("ote" in name for name in app.pressed) == 2


def test_the_menu_on_every_screen_is_pressed_only_until_it_is_known() -> None:
    names = [f"s{n}" for n in range(8)]
    menu = {f"Go {name}": name for name in names}
    app = App({"home": Page(), **{name: Page(dict(menu)) for name in names}})
    app.pages["home"].controls = dict(menu)
    app.pages["s7"].controls["Deep"] = "deep"
    app.pages["deep"] = Page()

    result = walk(app)

    assert {screen.id for screen in result.screens} == set(app.pages)
    assert result.ended == "nothing is left to try"
    # Ways through the menu are pressed again; each item is not tried on each of the nine screens.
    assert len(app.pressed) < 5 * len(menu)


def test_an_ok_that_closed_two_dialogs_is_pressed_in_the_third() -> None:
    dialogs = [f"d{n}" for n in range(MENU)]
    app = App(
        {
            "home": Page({name.upper(): name for name in dialogs}),
            **{name: Page({"Cancel": "home", "OK": ""}, small=True) for name in dialogs},
            "last": Page({"Cancel": "home", "OK": "goal"}, small=True),
            "goal": Page(),
        }
    )
    agreed: set[str] = set()

    def agree() -> None:
        agreed.add(app.path[-1])
        if len(agreed) == len(dialogs):
            app.pages["home"].controls["Last"] = "last"
        app.go("home")

    for name in dialogs:
        app.pages[name].controls["OK"] = agree
    assert "goal" in {screen.id for screen in walk(app).screens}


def test_the_hours_of_a_clock_are_not_all_pressed() -> None:
    """Each hour shows as another dialog that has all the hours again."""
    hours = [str(n) for n in range(1, 13)]
    app = App(
        {
            "home": Page({"Time": "clock 1", "Help": "help"}),
            "help": Page(),
            **{
                f"clock {at}": Page(
                    {h: f"clock {(int(at) + int(h)) % 12 + 1}" for h in hours},
                    rows=tuple(hours),
                    small=True,
                )
                for at in hours
            },
        }
    )
    result = walk(app)
    assert len(result.screens) <= NUMBERS_TRIED + 3
    assert "help" in {screen.id for screen in result.screens}
    assert result.ended == "nothing is left to try"


def test_today_is_the_first_day_of_a_calendar_that_is_pressed() -> None:
    days = [str(day) for day in range(1, 29)]
    app = App(
        {
            "home": Page(
                {"Previous month": "", **dict.fromkeys(days, ""), "24": "tasks"},
                rows=tuple(days),
            ),
            "tasks": Page(),
        }
    )

    result = Crawl(app, Rules(), 200, 10_000, today="24").run()

    assert app.pressed[0] == "24"
    assert {screen.id for screen in result.screens} == set(app.pages)


def test_a_list_of_choices_is_not_scrolled_when_its_rows_bring_nothing_new() -> None:
    years = tuple(f"Year {n}" for n in range(9))
    app = App(
        {
            "home": Page({"Pick": "years"}),
            "years": Page(
                dict.fromkeys(years[:5], "home"),
                rows=years,
                below=dict.fromkeys(years[5:], "home"),
                small=True,
            ),
        }
    )
    scrolls: list[Selector] = []
    app.scroll = lambda target: bool(scrolls.append(target))
    result = walk(app)
    assert not scrolls
    assert result.ended == "nothing is left to try"
    assert sum("Year" in name for name in app.pressed) == 2


def test_rows_that_open_another_page_of_their_own_screen_bring_something_new() -> None:
    """As in settings, whose pages the map may show as one screen."""
    rows = {name: f"page {name}" for name in "abcd"}
    app = App(
        {
            "home": Page({**rows}, rows=tuple(rows)),
            "last": Page(),
            **{to: Page({f"{to} {n}": "" for n in range(3)}) for to in rows.values()},
        }
    )
    app.pages["page d"].controls["page d 2"] = "last"
    look = app.look

    def one_card() -> Seen:
        seen = look()
        card = "home" if seen.screen_id.startswith("page") else seen.screen_id
        return replace(seen, screen_id=card)

    app.look = one_card
    result = walk(app)
    assert {screen.id for screen in result.screens} == {"home", "last"}


def test_scrolls_to_a_way_that_is_further_down() -> None:
    app = App(
        {
            "home": Page(below={"Deep": "deep"}),
            "deep": Page({"Bad": "", "Worse": "", "Good": "good"}),
            "good": Page(),
        }
    )

    def dies() -> None:
        app.death = "java.lang.IllegalStateException"

    app.pages["deep"].controls |= {"Bad": dies, "Worse": dies}
    assert {screen.id for screen in walk(app).screens} == {"home", "deep", "good"}


def test_ways_that_are_gone_do_not_send_it_back_and_forth() -> None:
    """As after a change of the language: two screens each know a way that is not there now."""
    app = App(
        {
            "home": Page({"More": "more", "Settings": "settings"}),
            "settings": Page({"More": "more"}),
            "more": Page({"Settings": "settings", "Change": "", "About": "about"}),
            "about": Page(),
        }
    )

    def change() -> None:
        del app.pages["home"].controls["More"], app.pages["settings"].controls["More"]
        app.path = ["", "home"]

    app.pages["more"].controls["Change"] = change
    result = walk(app)
    assert result.ended == "the screens that are left cannot be reached again"
    assert reasons(result)["About"] == app_map.UNOPENED_REASON_NOT_REACHED
    assert app.pressed.count("Settings") <= 6


def test_stops_at_a_limit_and_names_what_it_did_not_reach() -> None:
    app = App(
        {"home": Page({"A": "a", "B": "b", "C": "c"}), "a": Page(), "b": Page(), "c": Page()}
    )

    result = walk(app, inputs=2)

    assert result.actions == 2
    assert result.ended == "after 2 inputs, the limit"
    assert reasons(result) == dict.fromkeys("BC", app_map.UNOPENED_REASON_NOT_REACHED)


@pytest.mark.parametrize(
    ("error", "failed"), [(KeyboardInterrupt(), False), (TapError("device gone"), True)]
)
def test_what_was_seen_is_kept_when_it_ends_early(
    error: BaseException, failed: bool
) -> None:
    app = App({"home": Page({"A": "a", "Z": lambda: None}), "a": Page()})

    def end() -> None:
        raise error

    app.pages["home"].controls["Z"] = end

    result = walk(app)

    assert len(result.screens) == 2
    assert result.failed is failed
