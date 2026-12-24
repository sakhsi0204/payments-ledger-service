# 1. Store money as whole paise

**Status:** accepted

## Context

Every amount is added to a balance, and the ledger is only useful if those sums are exact. Floating-point numbers can't represent most decimal amounts: `0.1 + 0.2` is not `0.3`. The errors are tiny, but they add up, and then "all entries sum to zero" stops being true.

## Options

| Option | For | Against |
|---|---|---|
| `double` | Simple and fast | Not exact, so not an option for money |
| `BigDecimal` and `numeric(19,2)` | Exact, and reads like an amount | Scale and rounding must be right in every calculation; `10.0` and `10.00` are not equal in Java |
| **Whole paise in a `long` and `bigint`** | Exact, small, and compared with `=` | Callers must send paise, not rupees |

## Decision

Amounts are whole paise everywhere: in Java, in the database and in the API. Field names end in `Paise`, so the unit can't be mistaken.

## Consequences

- Sums are exact, and the database itself can check that balances don't go below zero.
- There is no rounding anywhere, because nothing is ever divided.
- The API refuses `10.5` and `"500"` instead of guessing what was meant.
- People expect rupees, so the front page converts them, using whole numbers only.
- A second currency would need a currency on each account, and care with currencies that don't have two decimals.
