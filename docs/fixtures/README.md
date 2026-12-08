# Shared test fixtures

Logic that exists on more than one client (Android in Kotlin, web in TypeScript) must behave the same
everywhere. The files here pin that behaviour down as data: **every platform must pass every case**.

| File | What | Android test | Web test |
|---|---|---|---|
| `meal-filter.json` | Searching, filtering and sorting the meal catalog | `android/app/src/test/java/dev/tasky/android/domain/MealFilterFixtureTest.kt` | reads the same file (vitest) |
| `cooking-timers.json` | Cooking mode: durations in EN/DE step text (ranges → upper bound, joined units, `½`) and the timer name for each | `android/app/src/test/java/dev/tasky/android/domain/CookingFixtureTest.kt` | — (web cooking mode not built yet) |
| `cooking-step-ingredients.json` | Cooking mode: which ingredients a step mentions (case/accent-insensitive whole words, EN/DE singular/plural, longest name first, section preference) | `CookingFixtureTest.kt` | — |
| `cooking-step-split.json` | Cooking mode: sentence boundaries and splitting long steps for display (not on `ca.`, `z.B.`, `e.g.`, `2.5`) | `CookingFixtureTest.kt` | — |
| `expense-line-split.json` | Expenses: each member's share and the balances of an expense with or without lines (per-line splits, the shared remainder, negative amounts, rounding by ascending id) | `android/app/src/test/java/dev/tasky/android/domain/ExpenseLineSplitFixtureTest.kt` | `web/src/lib/domain/expenses.test.ts` (vitest) |

## Rules

- The semantics are written at the top of each file (`_semantics`). They are the spec. If code and the text
  disagree, fix the code, or change the text, the cases and both implementations together in one PR.
- Add a case for every bug found on any platform before fixing it.
- Cases name ids, not positions: `expected` lists ids in the expected order. Extra fields such as
  `expected_names` are only there for people reading the file.
- Keep the files plain JSON (no comments) so every platform can read them without extra tools.
- Dates are local calendar dates (`YYYY-MM-DD`); each file gives its own `today`, so tests never depend on
  the clock.
