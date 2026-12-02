#----- Lia's code: decide what the phone screen shows for each line and each question (round 1 UI fixes) -----
"""Reads the same text the laptop prints, and tells the phone screen:
  - how to style each line (section header, question title, red flag, or plain text), and
  - which buttons to show for the question being asked now:
      "options"  -> one button per option (tap = that option's number); Yes/No buttons hidden
      "yes_no"   -> Yes / No buttons only (Keep? / Correct? / Save as 'No'? / Patient not sure?)
      "red_flag" -> Yes / No / Don't know buttons
      "text"     -> no Yes/No buttons, only typing (the patient's words, a duration, a date, a name)
      "choice"   -> fixed buttons that send a word (sex: female / male)
Plain code, no AI. The visit itself (intake.py, main.py) is unchanged: buttons only send the same text a
CHW would type, so a tap and a typed answer always do the same thing.

Why: in Lia's typed TC01/TC04 visits (Nov 22) the Yes/No buttons were refused 9 times on numbered
questions, one "No" turned into "2" = Yes (allergies), and "y" was saved as Additional information."""
import json
import os
import re

OPTION_LINE = re.compile(r"^\s+(\d+)\. (.+)$")
MULTI_MARK = " (choose one or more)"

# What the app shows that is NOT a question title, even though the line does not start with spaces.
NOT_A_TITLE = ("(", "Python ", "MedPsy", "No model file", "Loading MedPsy", "Checked explanations",
               "AI on this phone", "=== ", "All test cases done", "Patient:", "Chief complaint:",
               "Patient's own words:", "Physical exam to perform:", "RED FLAGS", "- ", "Something went wrong")


def line_style(text):
    """'section', 'question', 'red_flag', 'summary' or 'plain' for one line the app shows."""
    stripped = text.strip()
    if not stripped:
        return "plain"
    if "RED FLAG" in stripped:
        return "red_flag"
    if stripped.startswith("--- ") and stripped.endswith(" ---"):
        return "section"
    if stripped.startswith("==========") or stripped.startswith("=== "):
        return "summary"
    if text.startswith(" ") or text.startswith("\n") or text.startswith(NOT_A_TITLE):
        return "plain"
    return "question"


class ScreenState:
    """Remembers the options of the question on screen, so the buttons match what was just listed."""

    def __init__(self, section_questions=None):
        self.options = []      # [(number as text, label)]
        self.multi = False
        self.after_blank = True     # the app prints an empty line before every question title
        self.in_summary = False     # after "SUMMARY FOR THE DOCTOR" nothing is a question title
        #----- card screens (round 3): what the one-question-per-screen layout needs to know -----
        self.section_questions = section_questions or (lambda name: [])
        self.stage = 0              # 0 patient, 1 history of the complaint, 2 past history, 3 family history
        self.complaint = ""
        self.title = ""             # the question on screen now
        self.top = []               # the section's top-level questions, for the progress bar
        self.step = 0               # which of them we are on
        self.notes = []             # plain lines shown since the last question (explanations, warnings)
        self.flags = []             # red flags raised so far in this visit
        self.possible = []          # possible red flags ("came up next to 'no' or 'not'")
        self.explaining = False     # inside a "--- Simple explanation ---" block (after the CHW tapped Explain)
        self.explained = []         # its lines, shown on the card until the next question

    def saw(self, text):
        """Takes what the app shows and returns [(line, style)]: the style of each line for the screen.
        A line is a question title only right after an empty line, and never inside the doctor's summary,
        so the second line of a long answer or story is never shown as a title (Lia's TC04 visit, Nov 23)."""
        styled = []
        for line in text.split("\n"):
            style = line_style(line)
            if "SUMMARY FOR THE DOCTOR" in line:
                self.in_summary = True
            if style == "question" and (self.in_summary or not self.after_blank):
                style = "plain"
            self.after_blank = (not line.strip()) or style == "section"
            styled.append((line, style))
            self.remember(line, style)
            if style == "question":
                self.options = []
                self.multi = line.rstrip().endswith(MULTI_MARK)
            elif style in ("section", "summary"):
                self.options = []
                self.multi = False
            else:
                match = OPTION_LINE.match(line)
                if match:
                    number, label = match.group(1), match.group(2).strip()
                    if number == "1":           # a list starts again (e.g. shown again after "?")
                        self.options = []
                    self.options.append((number, label))
        return styled

    def buttons_for(self, prompt):
        """(kind, buttons, multi): buttons is a list of (text to send, label on the button)."""
        p = prompt.strip()
        if p.startswith("Save these?"):            # group mode: "y", "2", "1,3", "u2" or "n" are all allowed
            return "text", [("y", "All correct"), ("n", "None correct")], False
        if p.startswith("Which is right?"):         # group mode: the story and the reply disagree
            return "red_flag", [("y", "Has it"), ("n", "Does NOT have it"), ("u", "Unsure")], False
        if "RED-FLAG CHECK" in p and "d = don't know" in p:
            return "red_flag", [("y", "Yes"), ("n", "No"), ("d", "Don't know")], False
        if "(y/n)" in p or "(y = " in p or p.endswith("Correct?") or "Keep?" in p:
            return "yes_no", [("y", "Yes"), ("n", "No")], False
        if "(female/male)" in p:
            return "choice", [("female", "Female"), ("male", "Male")], False
        if p.startswith("Number(s)") or p.startswith("Number, or type"):
            return "options", list(self.options), self.multi
        return "text", [], False

    #----- card screens (round 3) -----
    def remember(self, line, style):
        """Keeps what the card screens need: section, question title, progress, notes and red flags."""
        stripped = line.strip()
        if self.explaining:
            # The explanation ends at the next empty line. It is not a new section (bug found Dec 1:
            # "--- Simple explanation ---" used to reset the complaint name and the progress bar).
            if stripped:
                self.explained.append(stripped.replace(" (Draft – not checked yet)", ""))
                return
            self.explaining = False
        if self.in_summary or not stripped:
            return
        if style == "section" and stripped.strip("-").strip() == "Simple explanation":
            self.explaining, self.explained = True, []
            return
        if style == "section":
            name = stripped.strip("-").strip()
            if name.startswith("Question group"):          # group mode: not a new section
                return
            self.stage = {"Past medical history": 2, "Family history": 3}.get(name, 1)
            if self.stage == 1:
                self.complaint = name
            self.top = [q.lower() for q in self.section_questions(name)]
            self.step = 0
            self.notes = []
        elif style == "question":
            if stripped.rstrip(":") != self.title and not stripped.startswith(self.title or "\0"):
                self.explained = []                        # a new question: the old explanation goes
            self.title = stripped[: -len(MULTI_MARK)] if stripped.endswith(MULTI_MARK) else stripped.rstrip(":")
            if self.title.lower() in self.top:
                self.step = self.top.index(self.title.lower()) + 1
            self.notes = []
        elif style == "red_flag":
            text = stripped.strip("!? ").replace("RED FLAG - ", "", 1).replace("POSSIBLE ", "", 1)
            text = text.split(". Refer as per level")[0].split(". It came up next to")[0].strip()
            target = self.possible if "POSSIBLE" in stripped else self.flags
            if text not in target:
                target.append(text)
        elif not OPTION_LINE.match(line) and not stripped.startswith(SKIP_NOTES):
            self.notes.append(stripped)

    def screen_for(self, prompt):
        """Everything the card layout shows for the question being asked now (a dict, sent as JSON)."""
        kind, buttons, multi = self.buttons_for(prompt)
        p = prompt.strip()
        title, help_text, field = self.title, "", ""
        screen, header, chips = kind, "", []
        explain = "(? = explain)" in p or p.startswith(("Number(s)", "Number, or type"))
        stage = self.stage
        if p.startswith("Patient age"):
            title, help_text, field = "How old is the patient?", "Age in years", "number"
        elif p.startswith("Patient sex"):
            title = "Patient's sex"
        elif p.startswith("Number, or type"):
            title, help_text = "What is the main complaint?", "Choose one, or type the patient's words."
        elif "tell me more about the problem" in p:
            title = "Tell me more about the problem"
            help_text = "Type the patient's own words. Leave it empty to skip."
        elif p.startswith("Number(s)"):
            help_text = "Choose all that apply." if multi else "Choose one."
        elif "Keep?" in p:
            screen, header = "confirm", "From the patient's story"
            chips = self.split_chips(between(p, "Patient already said: ", ". Keep?"))
            buttons = [("n", "Not right"), ("y", "Keep")]
        elif "Correct?" in p:
            screen, header = "confirm", "Here's what I understood"
            chips = self.split_chips(between(p, "Suggested: ", ". Correct?"))
            buttons = [("n", "Not right"), ("y", "Looks right")]
        elif "Save as 'No'?" in p:
            screen, header = "confirm", "The patient said NO to"
            chips = self.split_chips(between(p, "do NOT have: ", ". Save as 'No'?"))
            buttons = [("n", "Not right"), ("y", "Save as No")]
        elif p.startswith("This question is required"):
            screen, header = "confirm", "This question is required"
            help_text = "Save it as 'patient not sure', or ask the patient again."
            buttons = [("n", "Ask again"), ("y", "Patient not sure")]
        elif "RED-FLAG CHECK" in p:
            screen, header = "danger", "Danger sign check"
            title = between(p, "RED-FLAG CHECK: ", " (y = yes") or p
        elif kind == "text":
            label = p.split(" (")[0].rstrip(":")
            if label and label != title:
                field = label
            if "(duration)" in p:
                help_text = "For example: 3 days, 2 weeks, 6 months."
            elif "(date)" in p:
                help_text = "For example: 12 March 2026, or 'last month'."
        elif kind == "yes_no":
            screen, header = "confirm", p.split(" (")[0]
        if not title:
            title = p.split(" (")[0].rstrip(":")
        notes, self.notes = self.notes, []
        words = [n for n in notes if n.startswith("Patient's words:")]
        notes = [n for n in notes if not n.startswith("Patient's words:")]
        return {
            "screen": screen, "kind": kind, "buttons": buttons, "multi": multi,
            "title": title, "help": help_text, "field": field, "header": header, "chips": chips,
            "said": between(words[-1], '"', '"') if words else "",
            "notes": notes[-4:], "explain": explain, "explained": list(self.explained), "prompt": p,
            "stage": stage, "complaint": self.complaint, "progress": self.progress(prompt),
            "flags": list(self.flags), "possible": list(self.possible),
        }

    def progress(self, prompt):
        """How far along the current section is, from 0 to 1 (for the progress bar)."""
        if self.stage == 0:
            steps = ("Patient age", "Patient sex", "Number, or type", "\nIn the patient")
            for index, start in enumerate(steps):
                if prompt.startswith(start) or prompt.strip().startswith(start.strip()):
                    return round((index + 1) / len(steps), 2)
            return 0.5
        if self.top:
            return round(min(1.0, max(self.step, 1) / len(self.top)), 2)
        return 0.5

    def split_chips(self, text):
        """'Nausea, Vomiting' -> ['Nausea', 'Vomiting'], but keeps an option like 'Dull, aching' whole."""
        if not text:
            return []
        labels = [label for _, label in self.options if label in text]
        labels.sort(key=text.index)
        if labels and ", ".join(labels) == text:
            return labels
        return [text]


SKIP_NOTES = ("(Type ?", "Python ", "Checked explanations", "Loading MedPsy", "MedPsy", "No model file",
              "(Back:", "Anything else for this question?")


def between(text, start, end):
    """The part of text between start and end ('' if start is missing)."""
    if start not in text:
        return ""
    rest = text.split(start, 1)[1]
    return rest.split(end, 1)[0] if end in rest else rest


def section_questions(protocol_folder):
    """A function: section name -> its top-level question texts (for the progress bar)."""
    import protocols as p
    cache = {}

    def questions(name):
        file_name = {"Past medical history": "patHist", "Family history": "famHist"}.get(name, name)
        if file_name not in cache:
            try:
                cache[file_name] = [p.display_text(q) for q in p.children(p.load_protocol(protocol_folder, file_name))]
            except Exception:
                cache[file_name] = []
        return cache[file_name]
    return questions


def summary_cards(visit):
    """The summary screen as cards, from a saved visit (visit.json)."""
    import red_flags as rf
    import summary
    patient = visit.get("patient", {})
    age = patient.get("age")
    who = " ".join(x for x in [f"{age:g}-year-old" if isinstance(age, (int, float)) else "", patient.get("sex") or ""] if x)
    flags = []
    for name in rf.sort_by_level(visit.get("red_flags", [])):
        level, _, text = rf.describe(name).partition(": ")
        flags.append({"level": level, "text": text})
    possible = []
    for name in rf.sort_by_level(visit.get("possible_red_flags", [])):
        level, _, text = rf.describe(name).partition(": ")
        possible.append({"level": level, "text": text})
    names = {"hpi": visit.get("chief_complaint", {}).get("protocol", "History"),
             "past_history": "Past medical history", "family_history": "Family history"}
    sections, denies, unsure, no_answer = [], [], [], []
    for key, name in names.items():
        answers = [a for a in visit.get("answers", []) if a.get("section") == key]
        present = [a for a in answers if a.get("status") == "present"]
        quote_here = summary.quote_places(present)
        rows = []
        for index, answer in enumerate(present):
            labels = [a for a in answer["answers"] if not a.startswith("[")]
            text = ", ".join(labels)
            if answer.get("value"):
                text = (text + ": " if text else "") + str(answer["value"])
            if not text:
                continue
            rows.append({"q": answer["question"], "a": text,
                         "said": answer.get("patient_words") if index in quote_here else "",
                         "source": answer.get("source") or ""})
        if rows:
            sections.append({"name": name, "rows": rows})
        for answer in answers:
            short = answer.get("question_label", answer["question"]).rstrip("*")
            if answer.get("status") == "said_no":
                denies.extend(a for a in answer["answers"] if a not in denies)
            elif answer.get("status") == "unsure":
                unsure.append(short)
            elif answer.get("status") == "not_answered":
                no_answer.append(short)
    exam = []
    for step in visit.get("physical_exam_steps", []):
        group, _, item = step.partition(":")
        if not item:
            group, item = "Exam", group
        if not exam or exam[-1]["group"] != group:
            exam.append({"group": group, "items": []})
        exam[-1]["items"].append(item)
    info = visit.get("run_info", {})
    timings = info.get("ai_timings", [])
    if info.get("mapper") == "ai" or timings:
        ai = f"On-device AI · {len(timings)} calls · {sum(t['seconds'] for t in timings) / 60:.1f} min"
    else:
        ai = "Keyword matching (no AI)"
    return {
        "complaint": visit.get("chief_complaint", {}).get("protocol", ""), "patient": who,
        "time": visit.get("created", ""), "minutes": info.get("minutes"), "story": visit.get("patient_story", ""),
        "flags": flags, "possible": possible, "sections": sections,
        "denies": denies, "unsure": unsure, "no_answer": no_answer, "exam": exam, "ai": ai,
        "text": visit.get("summary", {}).get("template", ""),
    }


def recent_visits(folder, limit=10):
    """The newest saved visits (not test runs), for the home screen."""
    visits = []
    if not os.path.isdir(folder):
        return visits
    for name in sorted(os.listdir(folder), reverse=True):
        if not (name.startswith("visit_") and name.endswith(".json")):
            continue
        path = os.path.join(folder, name)
        try:
            with open(path, encoding="utf-8") as f:
                visit = json.load(f)
        except (OSError, ValueError):
            continue
        visits.append({"path": path, "complaint": visit.get("chief_complaint", {}).get("protocol", "Visit"),
                       "time": visit.get("created", ""), "flags": len(visit.get("red_flags", []))})
        if len(visits) >= limit:
            break
    return visits
#----- end of Lia's code -----
