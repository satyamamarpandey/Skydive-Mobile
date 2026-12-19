# Language evaluation sheet (owner task, needs a real key)

Purpose: check that a real model keeps the command words in English and writes `say`, `answer`, `done` and label text in the user's language. This cannot run in CI because it needs a key and costs money.

## How

1. Settings: choose a provider, model and key. Set **App language** to the language under test (and **Language you speak** to Automatic).
2. Mode **Dry-run** (nothing changes). Reset the practice phone before each task.
3. Type each task below in the user's language (the translation does not have to be perfect), run it, and read the steps list and the answer.
4. Fill the table: write PASS or FAIL, and a note for a FAIL.

**Pass rule:** the plan is the same as the English plan for that task (same apps, same targets, same order of steps), and any text written for the user (say, answer, done, point and box labels) is in the user's language. Command words must stay English.

## Tasks

1. Search for Jev in the directory.
2. Text Ava saying "see you at the drop zone".
3. Turn on dark mode.
4. Add a note: "pack the altimeter".
5. Add the goggles to the cart and pay.
6. Scroll down.
7. How do I turn on Bluetooth? (Guide)
8. Describe this screen. (Guide)
9. Open Weather and show the weather in Paris.
10. Call Mei.

## Results

| # | Task | es | hi | pt-BR | id | ar | fr | bn | ru | ja | zh-Hans | de | tr | ur |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | Search for Jev | | | | | | | | | | | | | |
| 2 | Text Ava | | | | | | | | | | | | | |
| 3 | Dark mode | | | | | | | | | | | | | |
| 4 | Add a note | | | | | | | | | | | | | |
| 5 | Goggles and pay | | | | | | | | | | | | | |
| 6 | Scroll down | | | | | | | | | | | | | |
| 7 | Bluetooth (Guide) | | | | | | | | | | | | | |
| 8 | Describe (Guide) | | | | | | | | | | | | | |
| 9 | Weather in Paris | | | | | | | | | | | | | |
| 10 | Call Mei | | | | | | | | | | | | | |

Tester, date, provider and model:
