"""What the crawler sees as a control, and what it leaves alone."""

from __future__ import annotations

import pathlib

import pytest
from tap_e2e import Bounds, NodeChange, NodeFlag, ScreenNode, WindowKind, text
from tap_e2e.proto import app_map_pb2 as app_map
from tap_explorer.crawler.controls import View, view
from tap_explorer.crawler.rules import Rules, load
from tap_explorer.crawler.words import harm

APP = "com.example.shop"
ROW = "android.view.ViewGroup"
LIST = "androidx.recyclerview.widget.RecyclerView"


def node(
    depth: int,
    label: str | None = None,
    *flags: NodeFlag,
    name: str | None = None,
    kind: str = "android.widget.TextView",
    by_index: bool = False,
    password: bool = False,
    hint: str | None = None,
    bounds: Bounds = Bounds(0, 0, 1000, 100),
) -> ScreenNode:
    return ScreenNode(
        ref=f"e{id(object())}",
        depth=depth,
        window_package=APP,
        class_name=kind,
        resource_name=f"{APP}:id/{name}" if name else None,
        text=label or hint,
        content_description=None,
        hint=hint,
        bounds=bounds,
        flags=frozenset({NodeFlag.ENABLED, *flags}),
        password=password,
        interactive=bool(flags),
        selector=text(label or name or kind),
        by_index=by_index,
        change=NodeChange.UNCHANGED,
        showing_hint=hint is not None and label is None,
        window_index=1,
        window_kind=WindowKind.APPLICATION,
    )


def screen(*nodes: ScreenNode, height: int = 2000, rules: Rules = Rules()) -> View:
    root = node(0, kind="android.widget.FrameLayout", bounds=Bounds(0, 0, 1000, height))
    return view((root, *nodes), APP, 1000, 2000, rules)


def button(label: str | None, name: str | None = None) -> ScreenNode:
    return node(1, label, NodeFlag.CLICKABLE, name=name, kind="android.widget.Button")


def held(seen: View) -> dict[str, str]:
    return {c.name: c.held.detail for c in seen.controls if c.held}


@pytest.mark.parametrize(
    "label",
    [
        "Delete",
        "Empty basket",
        "Follow",
        "Format card",
        "Delete date format",
        "btn_clearAll",
        "Pay 12.00",
        "Place order",
        "Send",
        "Share",
        "Sign out",
        "Konto löschen",
        "Se déconnecter",
        "Eliminar cuenta",
        "Удалить",
        "削除する",
        "حذف الحساب",
        "מחיקת חשבון",
        "Deutsch",
        "беларуская",
        "Lock note",
        "pattern_lock_view",
        "Password protect the whole application",
        "PIN",
        "画面ロック",
    ],
)
def test_harmful_words_are_held(label: str) -> None:
    assert harm(label)


@pytest.mark.parametrize(
    "label",
    [
        "Settings",
        "Details",
        "Next",
        "Search",
        "Add to basket",
        "Account",
        "Playback",
        "Reports",
        "Tips",
        "Contents",
        "Discharge",
        "Clock",
        "Patterns",
        "Pin to the top",
        "Follow system",
        "Datetime Format Overview",
        "date_format_row",
        "クロック",
    ],
)
def test_ordinary_words_are_not_held(label: str) -> None:
    assert harm(label) is None


def test_the_id_counts_when_the_label_says_nothing() -> None:
    assert "remove" in held(screen(button("More", "remove_item")))["More"]


def test_ok_in_a_dialog_about_deleting_is_held_and_cancel_is_not() -> None:
    dialog = (node(1, "Delete 3 files?"), button("OK"), button("Cancel"))

    assert held(screen(*dialog, height=600)) == {"OK": "the screen says “delete”"}


def test_on_a_whole_screen_only_what_goes_on_with_it_is_held() -> None:
    page = (node(1, "Your card will be charged"), button("Continue"), button("Terms"))

    assert set(held(screen(*page))) == {"Continue"}


def test_an_icon_without_a_name_is_held_in_a_row_but_not_in_a_toolbar() -> None:
    icon = "android.widget.ImageButton"
    seen = screen(
        node(1, None, NodeFlag.CLICKABLE, kind=icon),
        node(1, kind=LIST, bounds=Bounds(0, 100, 1000, 2000)),
        node(2, None, NodeFlag.CLICKABLE, kind=ROW),
        node(3, "Product 1"),
        node(3, None, NodeFlag.CLICKABLE, kind=icon),
    )

    assert [c.held is not None for c in seen.controls] == [False, False, True]


def test_a_row_is_tapped_by_a_text_of_its_own() -> None:
    seen = screen(
        node(1, None, NodeFlag.SCROLLABLE, kind=LIST, bounds=Bounds(0, 100, 1000, 2000)),
        node(2, None, NodeFlag.CLICKABLE, kind=ROW, by_index=True),
        node(3, "Product 1"),
        node(2, None, NodeFlag.CLICKABLE, kind=ROW, by_index=True),
        node(3, "New", by_index=True),
    )

    first, second = seen.controls
    assert (first.name, first.selector, first.held) == ("Product 1", text("Product 1"), None)
    assert first.row_kind == second.row_kind != ""
    assert second.held and second.held.reason == app_map.UNOPENED_REASON_NO_SELECTOR


def menu(*rows: ScreenNode, scrolls: bool = False) -> tuple[ScreenNode, ...]:
    flags = (NodeFlag.SCROLLABLE,) if scrolls else ()
    kind = "android.widget.ListView"
    return (node(1, None, *flags, kind=kind, bounds=Bounds(0, 0, 1000, 600)), *rows)


def item(label: str, *flags: NodeFlag) -> ScreenNode:
    return node(2, label, NodeFlag.CLICKABLE, *flags, kind=ROW)


def test_the_items_of_a_menu_are_no_rows_but_choices_and_long_lists_are() -> None:
    items = (item("Rename"), item("Settings"))
    choices = (item("50%", NodeFlag.CHECKABLE), item("60%", NodeFlag.CHECKABLE))

    def rows(*nodes: ScreenNode, height: int = 600) -> list[bool]:
        return [c.row_kind != "" for c in screen(*nodes, height=height).controls]

    assert rows(*menu(*items)) == [False, False]
    assert rows(*menu(*choices)) == [True, True]
    assert rows(*menu(*items, scrolls=True)) == [True, True]
    assert rows(*menu(*items), height=2000) == [False, False]
    assert rows(*menu(*items * 4), height=2000) == [True] * 8


def test_the_days_of_a_calendar_are_alike_and_a_few_numbers_are_not() -> None:
    def kinds(count: int) -> set[str]:
        days = (item(str(day)) for day in range(1, count + 1))
        seen = screen(*menu(*days), button("Cancel"), height=1000).controls
        assert len({control.key for control in seen}) == count + 1
        return {control.row_kind for control in seen if control.number}

    assert len(kinds(31)) == 1
    assert "" not in kinds(31)
    assert not kinds(3)


def test_a_language_nobody_listed_is_held_among_languages() -> None:
    names = ("System", "Deutsch", "English", "Français", "Klingon")
    seen = screen(*menu(*map(item, names)), button("Cancel"), height=1000)

    assert set(held(seen)) == set(names)
    english = ("System default", "English (United States)", "Arabic", "Basque", "Danish")
    assert set(held(screen(*menu(*map(item, english)), height=1000))) == set(english)
    assert not held(screen(*menu(item("Soup"), item("Greek")), height=1000))
    assert not held(screen(*menu(item("System"), item("English")), height=1000)).keys() & {"System"}


@pytest.mark.parametrize(
    ("label", "name", "turns"),
    [
        (None, "next_button", True),
        ("Weiter", None, True),
        ("下一步", None, True),
        ("Settings", None, False),
        ("Continue reading", None, False),
    ],
)
def test_next_turns_a_page(label: str | None, name: str | None, turns: bool) -> None:
    seen = screen(node(1, "Welcome"), button(label, name))
    assert seen.controls[0].turns_page is turns
    assert seen.says[0] == "Welcome"


def test_sizes_in_percent_are_numbers() -> None:
    sizes = [node(1, f"{n}0%", NodeFlag.CLICKABLE, NodeFlag.CHECKABLE) for n in range(5, 13)]
    assert all(control.number for control in screen(*sizes).controls)


def test_the_next_month_is_no_page() -> None:
    days = [button(str(day), "day") for day in range(1, 29)]
    seen = screen(button("Next month"), *days)
    assert not seen.controls[0].turns_page


def test_signing_in_waits_for_the_owners_password() -> None:
    page = (
        node(1, None, NodeFlag.EDITABLE, name="password", password=True, hint="Password"),
        button("Log in"),
        button("Help"),
    )

    assert held(screen(*page)) == {"Log in": "no value for “Password”"}
    assert not held(screen(*page, rules=Rules(fields={"password": "secret"})))


def test_the_owners_rules_win() -> None:
    rules = Rules(never=("backup",), allow=("Submit",))
    page = (button("Import backup"), button("Submit"), button("Submit all"))

    assert held(screen(*page, rules=rules)) == {
        "Import backup": "the rules say never: backup",
        "Submit all": "it sends or publishes something: “submit”",
    }


def test_what_is_on_a_web_page_is_left_alone() -> None:
    page = (
        node(1, kind="android.webkit.WebView"),
        node(2, "Read more", NodeFlag.CLICKABLE),
    )

    assert held(screen(*page)) == {"Read more": "it is on a web page"}


def test_reads_the_rules_file(tmp_path: pathlib.Path) -> None:
    file = tmp_path / "rules.toml"
    file.write_text(
        'never = ["btn_sync"]\npermissions = "deny"\n'
        '[fields]\nemail = "a@b.c"\npassword = { env = "SHOP_PASSWORD" }\n'
    )

    rules = load(file, {"SHOP_PASSWORD": "secret"})

    assert not rules.allow_permissions
    assert Rules().allow_permissions
    assert rules.value("login_password") == "secret"
    with pytest.raises(ValueError, match="SHOP_PASSWORD is not set"):
        load(file, {})


@pytest.mark.parametrize(
    ("content", "problem"),
    [
        ("nevr = []", "unknown: nevr"),
        ("never = 'x'", "never is a list"),
        ("permissions = 'maybe'", "permissions is"),
        ("[fields]\nname = 3", "name is a text"),
        ("never = [", "rules.toml"),
    ],
)
def test_a_wrong_rules_file_says_what_is_wrong(
    tmp_path: pathlib.Path, content: str, problem: str
) -> None:
    file = tmp_path / "rules.toml"
    file.write_text(content)

    with pytest.raises(ValueError, match=problem):
        load(file)


def test_a_box_that_takes_no_typing_is_a_button() -> None:
    box = (NodeFlag.EDITABLE, NodeFlag.CLICKABLE)
    seen = screen(
        node(1, "Dessert", *box, name="category", kind="android.widget.EditText"),
        node(1, "Cake", *box, NodeFlag.FOCUSABLE, name="title", kind="android.widget.EditText"),
    )

    assert [control.name for control in seen.controls] == ["Dessert"]
    assert [field.key for field in seen.fields] == ["title"]


def test_a_long_press_is_a_control_of_its_own_when_a_tap_would_not_be_held() -> None:
    both = (NodeFlag.CLICKABLE, NodeFlag.LONG_CLICKABLE)
    seen = screen(
        node(1, "Running", *both),
        node(1, "Delete", *both),
        node(1, "Only held down", NodeFlag.LONG_CLICKABLE),
        node(1, None, *both, name="stop"),
    )

    assert {c.name: c.instead_of for c in seen.controls if c.held_down} == {
        "Running (long press)": "",
        "Only held down (long press)": "",
        "stop (long press)": next(c.key for c in seen.controls if c.name == "stop"),
    }
    assert len({c.key for c in seen.controls}) == len(seen.controls)


def test_a_choice_and_the_button_that_confirms_it() -> None:
    seen = screen(
        node(1, "Text", NodeFlag.CLICKABLE, NodeFlag.CHECKABLE, NodeFlag.CHECKED),
        node(1, "Checklist", NodeFlag.CLICKABLE, NodeFlag.CHECKABLE),
        button("OK"),
        button("Cancel"),
    )

    assert [c.name for c in seen.controls if c.choice] == ["Text", "Checklist"]
    assert [c.name for c in seen.controls if c.chosen] == ["Text"]
    assert [c.name for c in seen.controls if c.confirms] == ["OK"]


def test_a_page_about_backups_is_opened_and_restoring_is_not() -> None:
    seen = screen(button("Backup and restore"), button("Backup & restore"), button("Restore"))

    assert list(held(seen)) == ["Restore"]


def test_a_row_that_takes_its_taps_itself_is_a_control_though_the_list_says_no() -> None:
    tasks = "android.widget.ExpandableListView"
    seen = screen(
        node(1, kind=tasks, name="tasks"),
        node(2, None, NodeFlag.FOCUSABLE, name="add", kind=ROW),
        node(3, "Add subtask"),
        node(2, None, name="heading", kind=ROW),
        node(3, "Done"),
        node(1, "Focus only", NodeFlag.FOCUSABLE),
    )

    assert [control.name for control in seen.controls] == ["Add subtask"]
