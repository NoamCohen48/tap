#!/usr/bin/env python3
"""Lists everything a form can change, and how. A trial script; it knows no app.

    inventory.py --open "COMMAND" --skip save,back [--out FILE] [--depth 2]

COMMAND opens the form afresh, from the shell; it runs before every probe, so no probe sees what the
one before it left. Every control that can be tapped or typed in is operated once per choice, and the
form is compared before and after. Needs a `tap-agent` session. It never taps what --skip names.
"""
import argparse, json, re, subprocess, sys, time

INPUTS = ("EditText", "AutoCompleteTextView")
SWITCHES = ("Switch", "CheckBox", "ToggleButton", "Chip")
OK = re.compile(r"^(ok|done|set|save|select|apply|confirm)$", re.I)
NO = re.compile(r"^(cancel|close|back|navigate up|dismiss|no)$", re.I)


def agent(*args):
    run = subprocess.run(["tap-agent", *args], capture_output=True, text=True, timeout=60)
    return run.returncode, run.stdout


def cls(node):
    return (node["class_name"] or "").rsplit(".", 1)[-1]


def rid(node):
    return (node["resource_name"] or "").rsplit("/", 1)[-1]


def look():
    """The front window's nodes, without the keyboard and the system bars."""
    for _ in range(4):
        code, out = agent("snapshot", "--json")
        if code == 0:
            data = json.loads(out)
            nodes = [n for n in data["nodes"] if n["window_kind"] == "APPLICATION"]
            if nodes:
                return data["front"], nodes
        time.sleep(1)
    return {"package_name": "?", "title": "?"}, []


def acts(node):
    return cls(node) in INPUTS or "CLICKABLE" in node["flags"]


def value(node):
    """What it holds: its own text, the texts inside it other than its label, and its marks."""
    own = "" if node["showing_hint"] else (node["text"] or "")
    parts = [own] + [t for t in node["inside"] if t not in (own, node["name"])]
    marks = [m for m in ("CHECKED", "SELECTED") if m in node["flags"] + node["inside_flags"]]
    if "ENABLED" not in node["flags"]:
        marks.append("DISABLED")
    if node["error"]:
        marks.append("ERROR " + node["error"])
    return (" / ".join(t for t in parts if t) + "".join(f" [{m.lower()}]" for m in marks)).strip()


def things(nodes):
    """{name: node}: each control, and each text outside a control. A repeated name gets a number."""
    out, until = {}, None
    ids = [rid(n) for n in nodes]
    for i, n in enumerate(nodes):
        if until is not None and n["depth"] > until:
            continue  # part of the control above it
        until = None
        inner = []
        if acts(n):
            for m in nodes[i + 1:]:
                if m["depth"] <= n["depth"]:
                    break
                inner.append(m)
            until = n["depth"]
        n["inside"] = [w for m in inner for w in (m["text"] or m["content_description"],) if w]
        n["inside_flags"] = [f for m in inner for f in m["flags"]]
        name = (rid(n) if ids.count(rid(n)) == 1 else "") or n["hint"]
        if not name and cls(n) in INPUTS:
            name = n["inside"][0] if n["inside"] else ""
        name = name or n["text"] or n["content_description"] or (n["inside"] or [""])[0]
        if not name:
            continue
        base, k = name, 2
        while name in out:
            name, k = f"{base}#{k}", k + 1
        n["name"] = base
        out[name] = n
    return out


def swipe_up(serial):
    subprocess.run(["adb", "-s", serial, "shell", "input swipe 540 1700 540 500 400"], check=False)
    time.sleep(0.6)


class Form:
    def __init__(self, options):
        self.o = options
        self.names = set()

    def where(self, seen=None):
        """"form" while most of the form's own names are still there; otherwise what is in front."""
        front, nodes = seen or look()
        same = len(self.names & set(things(nodes)))
        return "form" if same * 2 >= len(self.names) else front["package_name"]

    def open(self):
        subprocess.run(self.o.open, shell=True, executable="/bin/bash", stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, check=False)
        time.sleep(0.5)

    def read(self, scroll=True):
        front, nodes = look()
        found = things(nodes)
        if not self.names:
            self.names = set(found)
        self.front = "form"
        if scroll:
            swipe_up(self.o.serial)
            _, more = look()
            for name, node in things(more).items():
                found.setdefault(name, node)
        return found

    def tap(self, name, node=None):
        """Finds it by name on the screen as it is now; scrolls down once when it is not there."""
        for attempt in range(2):
            found = things(look()[1]).get(name)
            if found:
                b = found["bounds"]
                self.shell(f"input tap {(b['left'] + b['right']) // 2} {(b['top'] + b['bottom']) // 2}")
                time.sleep(0.9)
                return True
            if attempt == 0:
                swipe_up(self.o.serial)
        return False

    def shell(self, command):
        subprocess.run(["adb", "-s", self.o.serial, "shell", command], check=False)

    def text(self, node, words):
        subprocess.run(["adb", "-s", self.o.serial, "shell", "input", "text", words], check=False)
        time.sleep(0.4)
        # Close the keyboard only when it is up: Back would leave the form.
        shown = subprocess.run(["adb", "-s", self.o.serial, "shell", "dumpsys input_method"],
                               capture_output=True, text=True).stdout
        if "mInputShown=true" in shown:
            subprocess.run(["adb", "-s", self.o.serial, "shell", "input keyevent BACK"], check=False)
            time.sleep(0.5)


def compare(before, after, own):
    """What else changed: (changed, appeared, gone), leaving out the control itself."""
    changed = {k: (value(before[k]), value(after[k])) for k in before
               if k in after and k != own and value(before[k]) != value(after[k])}
    return changed, [k for k in after if k not in before], [k for k in before if k not in after]


def operable(name, node, skip):
    return acts(node) and not NO.match(name) and not any(s and s in name.lower() for s in skip)


def describe(nodes):
    """What a control opened: its kind, its choices {name: node}, and the name of what accepts it."""
    found = things(nodes)
    joined = " ".join([rid(n) for n in nodes] + [cls(n) for n in nodes]).lower()
    words = " ".join(w for n in nodes for w in (n["text"], n["content_description"]) if w).lower()
    accept = next((k for k, n in found.items() if acts(n) and (rid(n) == "button1" or OK.match(n["name"])
                                                               or OK.match(n["text"] or ""))), None)
    up = "navigate up" in words
    if "month_view" in joined or "datepicker" in joined or "date_picker" in joined or "next month" in words:
        kind = "date"
    elif "timepicker" in joined or "time_picker" in joined or "o'clock" in words or "select time" in words:
        kind = "time"
    elif up:
        kind = "opens a screen"
    elif any(cls(n) in INPUTS for n in nodes):
        kind = "text or number in a dialog"
    else:
        kind = "choice"
    choices = {k: n for k, n in found.items() if k != accept and not NO.match(n["name"])
               and not rid(n).startswith("button")
               and (acts(n) or cls(n) in ("CheckedTextView", "RadioButton"))}
    return kind, choices, accept


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--open", required=True)
    p.add_argument("--serial", required=True)
    p.add_argument("--skip", default="save,back")
    p.add_argument("--depth", type=int, default=2)
    p.add_argument("--choices", type=int, default=10)
    p.add_argument("--out", default="inventory.json")
    o = p.parse_args()
    skip = [s.strip().lower() for s in o.skip.split(",")]
    form = Form(o)
    result = {}
    seen = set()

    def note(name, how, before, own):
        after = form.read()
        changed, appeared, gone = compare(before, after, own)
        if own in after:
            result[name]["values"].append(value(after[own]))
        if changed or appeared or gone:
            result[name]["effects"].append(
                {"when": how, "changes": changed, "shows": appeared, "hides": gone})
        return after, appeared

    def probe(path, names, start, depth):
        """path: the steps [(name, node, choice)] that bring the form where `names` can be seen."""
        for name in names:
            if name in seen or not operable(name, start[name], skip):
                continue
            seen.add(name)
            node = start[name]
            entry = result[name] = {"class": cls(node), "default": value(node), "kind": "", "values": [],
                                    "opens": None, "effects": [],
                                    "appears after": [f"{n} = {c}" for n, _, c in path]}
            print("probing", name, file=sys.stderr, flush=True)

            def reach():
                form.open()
                for n, nd, choice in path:
                    form.tap(n, nd)
                    if choice:
                        pick(choice)
                return form.read(scroll=False)

            def pick(choice):
                form.tap(choice)
                _, _, accept = describe(look()[1])
                if accept and form.where() != form.front:
                    form.tap(accept)

            new = []
            reach()
            if not form.tap(name, node):
                entry["kind"] = "could not be tapped"
                continue
            if cls(node) in INPUTS:
                entry["kind"] = "text"
                form.text(node, "7")
                new.append((None, *note(name, "typing", start, name)))
            else:
                front, nodes = look()
                here = form.where((front, nodes))
                if here == "form":
                    entry["kind"] = "switch" if "CHECKABLE" in node["flags"] + node["inside_flags"] \
                        else "acts in place"
                    new.append((None, *note(name, "tapping it", start, name)))
                elif here != package:
                    entry["kind"], entry["opens"] = "opens another app", here
                else:
                    kind, choices, accept = describe(nodes)
                    entry["kind"] = kind
                    entry["opens"] = [f"{k}: {value(n)}" for k, n in things(nodes).items()][:45]
                    entry["accept"] = accept
                    if kind == "date":
                        picks = [k for k in things(nodes) if re.search(r"(^|\D)(14|15)(\D|$)", k)][:2]
                    elif kind == "time":
                        picks = [k for k in things(nodes) if re.match(r"(3|9) (o'clock|hours)", k)]
                    elif kind == "choice":
                        picks = list(choices)[:o.choices]
                    else:
                        picks = []
                    for words in picks:
                        reach()
                        form.tap(name)
                        form.tap(words)
                        seen_now = look()
                        if form.where(seen_now) != "form":
                            accept = describe(seen_now[1])[2]
                            if accept:
                                form.tap(accept)
                                seen_now = look()
                        if form.where(seen_now) != "form":
                            entry["effects"].append({"when": words, "opens": [
                                f"{k}: {value(n)}" for k, n in things(seen_now[1]).items()][:25]})
                            continue
                        new.append((words, *note(name, words, start, name)))
            json.dump(result, open(o.out, "w"), indent=1, ensure_ascii=False)
            if depth > 1:
                for words, after, appeared in new:
                    fresh = [a for a in appeared if a not in seen]
                    if fresh:
                        probe(path + [(name, node, words)], fresh, after, depth - 1)

    form.open()
    start = form.read()
    package = look()[1][0]["window_package"]
    probe([], list(start), start, o.depth)
    json.dump(result, open(o.out, "w"), indent=1, ensure_ascii=False)
    for name, e in result.items():
        print(f"\n{name} ({e['kind']}), default {e['default']!r}")
        if e["appears after"]:
            print("  appears after:", "; ".join(e["appears after"]))
        if e["values"]:
            print("  values:", " | ".join(dict.fromkeys(e["values"])))
        elif e["opens"]:
            print("  opens:", e["opens"] if isinstance(e["opens"], str) else " | ".join(e["opens"]))
        for f in e["effects"]:
            if "opens" in f:
                print(f"  {f['when']} -> opens: " + " | ".join(f["opens"]))
                continue
            bits = [f"{k}: {a!r} -> {b!r}" for k, (a, b) in f["changes"].items()]
            bits += [f"shows {k}" for k in f["shows"]] + [f"hides {k}" for k in f["hides"]]
            print(f"  {f['when']} -> " + "; ".join(bits))


if __name__ == "__main__":
    main()
