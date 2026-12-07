#----- Lia's code: check the card screens (round 3) on all 5 test cases, no phone needed -----
r"""Plays TC01-TC05 (answer-sheet patient + simulated CHW, keyword app, no AI) in both intake modes and
checks the screen the phone would draw for EVERY question (screen_ui.ScreenState.screen_for):
  - every screen has a clear title (never the raw "(y/n)" prompt),
  - option screens list exactly the options the app just printed,
  - AI / story suggestions show their options as chips, with Yes (y) and No (n) buttons,
  - danger-sign checks have Yes / No / Don't know, the progress bar stays between 0 and 1,
  - a red flag, once raised, stays on every later screen of the visit,
and that the summary cards can be built for every finished visit (red flags, exam steps, answers).
Ends with "PROBLEMS: 0" when everything matches. Add --show to print one example of each screen.

How to run (from the project folder):
  Windows (PowerShell):
    $PROTOCOLS = "..\intelehealth-ayu-protocols\protocols\v2\All Protocols (JSON)"
    python test_card_screens.py "$PROTOCOLS"
  Mac (Terminal):
    PROTOCOLS="../intelehealth-ayu-protocols/protocols/v2/All Protocols (JSON)"
    python test_card_screens.py "$PROTOCOLS"
"""
import json
import os
import sys

here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, here)
sys.path.insert(0, os.path.join(here, "android", "app", "src", "main", "python"))
import main
import screen_ui
from keyword_mapper import KeywordMapper
from sim_patient import SheetPatient, SimulatedCHW

protocols = sys.argv[1]
show = "--show" in sys.argv
cases = json.load(open(os.path.join(here, "eval_cases.json"), encoding="utf-8"))["cases"]
sheets = json.load(open(os.path.join(here, "eval_patient_answers.json"), encoding="utf-8"))
problems, examples, counts = [], {}, {}


class Watch:
    """Sits between the app and the simulated CHW, and checks the screen of every question."""
    def __init__(self, chw, case_id):
        self.chw, self.case_id = chw, case_id
        self.state = screen_ui.ScreenState(screen_ui.section_questions(protocols))
        self.listed, self.last_stage, self.flags_seen = [], 0, set()
        self.explain_tried = set()      # TC01 only: tap Explain once on each kind of screen
        self.waiting = None             # (kind, title, complaint, stage) of the screen where Explain was tapped

    def show(self, text=""):
        for line in text.split("\n"):
            match = screen_ui.OPTION_LINE.match(line)
            if match:
                if match.group(1) == "1":
                    self.listed = []
                self.listed.append((match.group(1), match.group(2).strip()))
        self.state.saw(text)
        self.chw.show(text)

    def problem(self, what, spec):
        problems.append((self.case_id, what, spec["prompt"][:80], spec["title"][:60]))

    def ask(self, prompt):
        spec = self.state.screen_for(prompt)
        json.dumps(spec)                                   # must be sendable to the phone
        kind = spec["screen"]
        # Explain ("?"): the same question comes back, with the explanation on the card,
        # and the complaint name and progress section do not change.
        if self.waiting:
            before, self.waiting = self.waiting, None
            if not spec["explained"]:
                self.problem("explanation not on the card", spec)
            if (spec["title"], spec["complaint"], spec["stage"]) != before[1:]:
                self.problem("Explain changed the title / complaint / section", spec)
        elif (self.case_id == "TC01" and spec["explain"] and kind not in self.explain_tried
              and "main complaint" not in spec["title"]):
            self.explain_tried.add(kind)
            self.waiting = (kind, spec["title"], spec["complaint"], spec["stage"])
            return "?"
        counts[kind] = counts.get(kind, 0) + 1
        examples.setdefault(kind + (" multi" if spec["multi"] else ""), spec)
        if not spec["title"] or "(y/n)" in spec["title"] or spec["title"].startswith("Number"):
            self.problem("unclear title", spec)
        if kind == "options" and [tuple(b) for b in spec["buttons"]] != self.listed:
            self.problem("options differ from the list", spec)
        if kind == "confirm":
            sends = [b[0] for b in spec["buttons"]]
            if sends != ["n", "y"]:
                self.problem("confirm buttons are not No/Yes", spec)
            if any(word in prompt for word in ("Keep?", "Correct?", "Save as 'No'?")) and not spec["chips"]:
                self.problem("suggestion without chips", spec)
        if kind == "danger" and [b[0] for b in spec["buttons"]] != ["y", "n", "d"]:
            self.problem("danger check buttons", spec)
        if not 0 <= spec["progress"] <= 1:
            self.problem("progress out of range", spec)
        if spec["stage"] < self.last_stage:
            self.problem("progress went back a section", spec)
        self.last_stage = spec["stage"]
        if not self.flags_seen <= set(spec["flags"]):
            self.problem("a red flag disappeared", spec)
        self.flags_seen = set(spec["flags"])
        return self.chw.ask(prompt)


explained_kinds = set()
for mode in ("one", "group"):
    for case in cases:
        watch = Watch(SimulatedCHW(case, SheetPatient(case, sheets[case["id"]])), case["id"])
        visit = main.run_visit(watch, KeywordMapper(), protocols, intake_mode=mode)
        explained_kinds |= watch.explain_tried
        cards = screen_ui.summary_cards(visit)
        json.dumps(cards)
        if len(cards["flags"]) != len(visit["red_flags"]):
            problems.append((case["id"], "summary red flags", cards["flags"], visit["red_flags"]))
        if sum(len(g["items"]) for g in cards["exam"]) != len(visit["physical_exam_steps"]):
            problems.append((case["id"], "summary exam steps"))
        if not cards["sections"]:
            problems.append((case["id"], "summary has no answers"))
        if set(watch.flags_seen) != set(t.split(" (")[0] for t in watch.flags_seen):
            pass
        if mode == "one" and case["id"] == "TC01":
            examples["SUMMARY TC01"] = cards

print("screens checked:", sum(counts.values()), counts)
print("Explain tapped on:", sorted(explained_kinds))
if show:
    for name, spec in examples.items():
        print(f"\n--- {name} ---")
        print(json.dumps(spec, indent=1, ensure_ascii=False)[:1500])
print("PROBLEMS:", len(problems))
for problem in problems[:25]:
    print("  ", problem)
#----- end of Lia's code -----
