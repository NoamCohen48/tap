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


def value(node):
    if node["showing_hint"]:
        text = ""
    else:
        text = node["text"] or ""
    flags = node["flags"]
    marks = [m for m in ("CHECKED", "SELECTED") if m in flags]
    if "ENABLED" not in flags:
        marks.append("DISABLED")
    if node["error"]:
        marks.append("ERROR " + node["error"])
    return (text or node["content_description"] or "") + "".join(f" [{m.lower()}]" for m in marks)


def things(nodes):
    """{name: node} for everything with a name; repeated ids get a number."""
    out = {}
    for n in nodes:
        name = rid(n) or n["hint"] or n["content_description"] or n["text"]
        if not name:
            continue
        base, i = name, 2
        while name in out:
            name, i = f"{base}#{i}", i + 1
        out[name] = n
    return out


def swipe_up(serial):
    subprocess.run(["adb", "-s", serial, "shell", "input swipe 540 1700 540 500 400"], check=False)
    time.sleep(0.6)


class Form:
    def __init__(self, options):
        self.o = options
        self.probes = 0

    def open(self):
        subprocess.run(self.o.open, shell=True, executable="/bin/bash", stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, check=False)
        time.sleep(0.5)

    def read(self, scroll=True):
        front, nodes = look()
        self.front = (front["package_name"], front["title"], len({n["window_index"] for n in nodes}))
        found = things(nodes)
        if scroll:
            swipe_up(self.o.serial)
            _, more = look()
            for name, node in things(more).items():
                found.setdefault(name, node)
        return found

    def tap(self, name, node):
        """By id, else by its words; scrolls down once when it is not on screen."""
        number = re.search(r"#(\d+)$", name)
        index = f",index={int(number[1]) - 1}" if number else ""
        if rid(node):
            how = f"id={rid(node)}{index}"
        elif node["text"]:
            how = f"text={node['text']}{index}"
        else:
            how = f"desc={node['content_description']}{index}"
        code, _ = agent("tap", how, "--no-settle")
        if code:
            swipe_up(self.o.serial)
            code, _ = agent("tap", how, "--no-settle")
        time.sleep(0.7)
        return code == 0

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
    if any(s and s in name.lower() for s in skip) or NO.match(value(node)):
        return False
    return cls(node) in INPUTS or "CLICKABLE" in node["flags"]


def describe(nodes):
    """What a control opened: its kind, its choices, and the button that accepts it."""
    names = {rid(n) for n in nodes} | {cls(n) for n in nodes}
    joined = " ".join(names).lower()
    accept = next((n for n in nodes if rid(n) == "button1" or
                   ("CLICKABLE" in n["flags"] and OK.match(n["text"] or ""))), None)
    if "month_view" in joined or "datepicker" in joined or "date_picker" in joined or "calendar_grid" in joined:
        kind = "date"
    elif "timepicker" in joined or "time_picker" in joined or "clock_face" in joined:
        kind = "time"
    elif any(cls(n) in INPUTS for n in nodes):
        kind = "text or number in a dialog"
    else:
        kind = "choice"
    choices = []
    for n in nodes:
        words = n["text"] or n["content_description"]
        if words and n is not accept and not NO.match(words) and not rid(n).startswith("button") \
                and ("CLICKABLE" in n["flags"] or cls(n) in ("CheckedTextView", "RadioButton")):
            choices.append(n)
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
                agent("tap", f"text={choice}", "--no-settle")
                time.sleep(0.6)
                _, now = look()
                _, _, accept = describe(now)
                if accept is not None and rid(accept) == "button1":
                    agent("tap", "id=android:id/button1", "--no-settle")
                    time.sleep(0.6)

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
                home = form.front
                front, nodes = look()
                here = (front["package_name"], front["title"], len({n["window_index"] for n in nodes}))
                still = [k for k in things(nodes) if k in start]
                if here == home and len(still) > 3:
                    entry["kind"] = "switch" if cls(node) in SWITCHES else "acts in place"
                    new.append((None, *note(name, "tapping it", start, name)))
                elif here[0] != home[0]:
                    entry["kind"], entry["opens"] = "opens another app", here[0]
                else:
                    kind, choices, accept = describe(nodes)
                    entry["kind"] = kind
                    entry["opens"] = [value(n) for n in nodes if n["text"] or n["content_description"]][:40]
                    if kind == "date":
                        days = [n for n in nodes if (n["text"] or "") in ("27", "28", "15", "14")]
                        picks = [(d["text"], d) for d in days[:2]]
                    elif kind == "time":
                        picks = [(n["content_description"], n) for n in nodes
                                 if re.match(r"(3|9) (o'clock|hours)", n["content_description"] or "")]
                    elif kind == "choice":
                        picks = [(n["text"] or n["content_description"], n) for n in choices][:o.choices]
                    else:
                        picks = []
                    for words, choice in picks:
                        reach()
                        form.tap(name, node)
                        agent("tap", f"text={choice['text']}" if choice["text"]
                              else f"desc={choice['content_description']}", "--no-settle")
                        time.sleep(0.6)
                        front, nodes = look()
                        now = (front["package_name"], front["title"], len({n["window_index"] for n in nodes}))
                        if now != home:
                            _, _, accept = describe(nodes)
                            if accept is None:
                                entry["effects"].append({"when": words, "opens": [
                                    value(n) for n in nodes if n["text"] or n["content_description"]][:20]})
                                continue
                            form.tap("ok", accept)
                            front, nodes = look()
                            now = (front["package_name"], front["title"], len({n["window_index"] for n in nodes}))
                            if now != home:
                                entry["effects"].append({"when": words, "opens": [
                                    value(n) for n in nodes if n["text"] or n["content_description"]][:20]})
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
