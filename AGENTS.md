# AGENTS.md: handoff notes for AI coding agents

This file tells an AI coding agent (or a new team member) how this repository works, how to run and test it,
and which rules to follow. `README.md` has the full working log in date order; `finetune/README.md` covers
fine-tuning.

## What this project is

An offline patient history-taking app for community health workers (CHWs), built for the Intelehealth design
challenge (JHU AI-ML for Global Health, Group 6).

- Intelehealth's v2 protocol files decide every question and its order. The AI never chooses questions.
- MedPsy-1.7B (Qwen3-1.7B base, LoRA fine-tuned, 4-bit GGUF) runs offline through llama.cpp. It only maps the
  patient's words to a protocol option (or 0 = nothing matches), answers yes/no double-checks, copies short
  values from the patient's story, and explains medical terms when the CHW types "?".
- The CHW confirms or rejects every AI suggestion. The record (`visit.json`) holds only protocol options,
  CHW-typed values and the patient's own words. The summary is written by plain code, not by the AI
  (`main.py --ai-summary` adds an optional AI summary; it is off by default and was not used in any result).
- Red flags come from fixed rules in `red_flags.py` (78 rules, 4 levels: Emergent, Immediate, Urgent, Refer),
  not from the model.
- The same Python files run in a terminal on a laptop and inside the Android app (`android/`, Kotlin +
  Chaquopy).

## Status

- Frozen on November 27, 2026 (app version 1.2; version 1.3 changed the screens only). All reported results
  come from the frozen version.
- Lia's card screens were merged on December 6, 2026 (layout only). They pass `test_screen_ui.py` and
  `test_card_screens.py` but have not been tested on a phone yet.
- Not finished: FHIR export, a step-by-step physical exam walk-through, languages other than English
  (questions can be shown in Hindi; the AI works in English), clinician review of the red-flag rules and of
  `explanations.json`.

## Files

| Path | What it is |
|---|---|
| `main.py` | Starts a visit in the terminal (`--protocols`, `--model`, `--intake one/group`, `--language`) |
| `intake.py` | Walks the protocol question by question; story pre-fill; records answers; checks red flags after every answer |
| `intake_group.py`, `followup.py` | Optional multi-question mode (several questions at once, then follow-ups) |
| `protocols.py` | Reads the Intelehealth v2 protocol JSON files |
| `ai_mapper.py` | All MedPsy calls: the fixed prompts (`*_RULES`), output grammars, double-check, plain-code checks |
| `keyword_mapper.py` | No-AI version with the same interface (used when no model is given) |
| `local_llm.py` | Loads a GGUF model with llama-cpp-python |
| `negation.py` | Finds options the patient denied ("no", "not", "nahi", ...) |
| `red_flags.py`, `red_flag_cases.csv` | Red-flag rules and their test cases |
| `explanations.py`, `explanations.json` | "?" explanations: checked list first, live AI explanation otherwise (labeled and logged) |
| `repeated_questions.py`, `summary.py` | Skips repeated history questions; writes the plain-code summary |
| `evaluate_mapping.py`, `test_cases.csv` | Single-answer tests (E1: model comparison) |
| `compare_intake_modes.py`, `workload_report.py` | Intake mode comparison and AI work per visit (E2) |
| `evaluate_visits.py`, `sim_patient.py`, `judge.py` | Whole-visit evaluation loop (E5): simulated patient + simulated CHW + judge |
| `eval_cases*.json`, `eval_key_facts*.csv`, `eval_patient_answers*.json` | The 15 team test cases, key facts and answer sheets |
| `smoke_test.py`, `test_*.py` | Quick tests (see below) |
| `android/` | Android app; `android/app/src/main/python/` holds the phone-only Python (`app_bridge.py`, `screen_ui.py`, `visit_replay.py`) |
| `finetune/` | Fine-tuning data (`sentences.jsonl`, `targets.jsonl`, `data/`), data-building scripts, PEFT and Unsloth notebooks, `score_gguf.py` |

## Not in this repository

- The model file `medpsy-1.7b-unsloth-q4_k_m.gguf` (1.1 GB). Get it from the team, or rebuild it with
  `finetune/finetune_medpsy_unsloth.ipynb` (free Colab T4, about 21 minutes). The original MedPsy GGUF files
  are on Hugging Face (`qvac/MedPsy-1.7B-GGUF`).
- The protocol files: `git clone https://github.com/Intelehealth/intelehealth-ayu-protocols.git`, then use
  `protocols/v2/All Protocols (JSON)`.
- Dr. Verma's 10 unseen cases and all evaluation results (`eval_results/`). These are private.

## Setup and run

```bash
pip install llama-cpp-python
PROTOCOLS="intelehealth-ayu-protocols/protocols/v2/All Protocols (JSON)"

python main.py --protocols "$PROTOCOLS"                                              # no AI
python main.py --protocols "$PROTOCOLS" --model medpsy-1.7b-unsloth-q4_k_m.gguf     # final app
```

## Tests to run after any change

```bash
python smoke_test.py "$PROTOCOLS"                                    # a whole visit with automatic answers
python -c "import evaluate_mapping as e; e.check_red_flag_cases()"   # red-flag rules, no AI needed
python test_screen_ui.py . "$PROTOCOLS"                              # phone screens: expect PROBLEMS: 0
python test_card_screens.py "$PROTOCOLS"                             # card screens: expect PROBLEMS: 0
```

With a model: `python evaluate_mapping.py "$PROTOCOLS" <model.gguf>` (reads `test_cases.csv`).

## Android build

Open `android/` in Android Studio (NDK 30.0.16248370, CMake 4.1.2). `android/local.properties` (not on GitHub)
needs `protocols.dir=<path to "All Protocols (JSON)">` and `python.build=<a Python 3.14>`. From the command
line: `cd android && ./gradlew assembleDebug` (set `JAVA_HOME` to Android Studio's bundled JBR if Java is
missing). The first build compiles llama.cpp and takes 5 to 10 minutes. On the phone, tap **Load model** and
pick the GGUF file.

## Evaluation loop

`python evaluate_visits.py "$PROTOCOLS" --model <model.gguf>` plays every test case through the app and writes
`eval_results/<date-time>/report.md`. The simulated patient and judge use Claude (needs the `anthropic`
package and your own API key in the environment) or, for free, a local model with `--local-llm`. `--offline`
tests the loop only. Recall: captured = 1, partly = 0.5, missed = 0.

## Rules

1. Never commit Dr. Verma's cases or anything in `eval_results/`. `.gitignore` covers `eval_results/`,
   `eval_cases_private*.json` and `eval_key_facts_private*.csv`; keep it that way.
2. Never put an API key in any file.
3. Never commit `.gguf` model files.
4. The model was fine-tuned on the exact prompts in `ai_mapper.py`. Changing a prompt, an option grammar or the
   order of options means the fine-tuned model may behave differently: retrain (see `finetune/`) and rerun the
   evaluation before trusting results.
5. Keep the design: the protocol picks the questions, the AI only picks options (or 0) and answers yes/no, and
   the CHW confirms. Do not let the model write free text into the record.
6. Changes to questions or red-flag rules need `red_flag_cases.csv` and the smoke test to pass, and should be
   reviewed by a clinician.
7. Keep the code style: plain, step-by-step Python with readable names. Python changes reach the Android app at
   the next build, so run the screen tests too.
