# Masroof API

**Photograph a receipt, and the rest fills itself in.** Masroof (مصروف, *expense*) is the expense app of a consulting company in Dubai. The server
reads the receipt, says in one sentence what is wrong with it before anything is handed in, lets a manager approve with a tap, brings card
payments and receipts together, finds the VAT that can be reclaimed and pays people back.

This repository is the server: Kotlin, Ktor, PostgreSQL.
App for phone and web (Expo, React Native): **[expense-management-system-fe](https://github.com/vaseem148/expense-management-system-fe)**

> "Seventh Dune Consulting", its people, shops, receipts and tax numbers are made up. Masroof is a portfolio project: it is connected to no bank
> and no tax authority, and no tax adviser has checked its reading of the law.

[Proof](#proof) · [Architecture](#architecture) · [Quick start](#quick-start) · [The demo company](#the-demo-company) ·
[Reading](#reading) · [Rules](#rules) · [Claims and money](#claims-and-money) · [Cards](#cards) · [Budgets](#budgets) · [VAT](#vat) ·
[Measurements](#measurements) · [Security](#security) · [Tests](#tests) · [Deploy](#deploy) · [Limits](#limits)

## Proof

| Claim | What tries to break it |
| --- | --- |
| One receipt never belongs to two card payments, also when two people press at the same moment | [`CardsTest`](service/src/test/kotlin/masroof/service/card/CardsTest.kt), a unique index behind it |
| The pairs of payments and receipts are the best of all possible ones | [`AssignmentTest`](core/src/test/kotlin/masroof/core/match/AssignmentTest.kt) against every other assignment, up to 6 x 7 |
| A pair that somebody took apart never comes back by itself, whatever happens afterwards | [`CardMatchingTest`](service/src/test/kotlin/masroof/service/card/CardMatchingTest.kt), random days in the life of a card |
| Nobody decides about their own claim, not even an administrator, and nobody takes both steps of an approval | [`ClaimFlowTest`](core/src/test/kotlin/masroof/core/claim/ClaimFlowTest.kt): every action in every state by everybody; a check in the database |
| No dirham is counted twice in a budget, although an expense and the card payment behind it are two rows | [`DepartmentBudgetsTest`](service/src/test/kotlin/masroof/service/budget/DepartmentBudgetsTest.kt) adds up by hand |
| "80 % likely" is 80 % | [`BudgetsTest`](core/src/test/kotlin/masroof/core/budget/BudgetsTest.kt): ten thousand made-up companies |
| The sums of a VAT quarter are the sums of its lines, on the page and in the file | [`VatReportsTest`](service/src/test/kotlin/masroof/service/vat/VatReportsTest.kt) |
| The contract is true | every answer that any test gets is held against [`openapi.yaml`](service/src/main/resources/openapi/openapi.yaml) |

## Architecture

```mermaid
flowchart LR
  P["Phone, browser"] -- "HTTP" --> C["Contract<br/>roles, types, limits"]
  subgraph service [service: Ktor]
    C --> R["Receipts<br/>files, reading"]
    C --> E["Expenses, claims,<br/>payments"]
    C --> K["Cards, budgets,<br/>VAT, administration"]
    J["Jobs"] --> R
    J --> D["Demo company"]
  end
  subgraph core [core: plain Kotlin]
    X["Rules, VAT, matching,<br/>forecast, claim states,<br/>receipt text to fields"]
  end
  R & E & K --> X
  R & E & K & J --> DB[("PostgreSQL")]
  R -. "with a key" .-> A["Claude"]
```

- **[`core`](core) decides, [`service`](service) asks.** Everything that is right or wrong about an expense is plain Kotlin without HTTP, a database or a clock of its own, so a test
  of a rule takes milliseconds and needs nothing.
- **The contract comes first.** [`openapi.yaml`](service/src/main/resources/openapi/openapi.yaml) is written by hand. The server takes addresses, roles and limits from it, refuses what does not
  fit before any code sees it, and the types of the app are generated from it. There is no second list of routes.
- **One order of locks.** Whoever changes something that belongs to a person locks that person first (several people: the smallest id first). So everything of one person happens one after the other, nobody
  waits for anybody else, and nobody waits in a circle. Unique indexes and checks stand behind it in case somebody forgets.
- **One definition for every sum.** What a claim adds up to, what a department has spent and what somebody still owes are three views in the database. Lists, home page, budgets and forecast read them;
  nobody adds up a second time.
- **No queue, no cache server, no broker.** A receipt that waits to be read is a row, taken with `SKIP LOCKED` and taken again when the server died in the middle.

| Concern | Choice |
| --- | --- |
| Language | Kotlin 2.5 on Java 25; every warning of the compiler is an error |
| Web | Ktor 3.6 on Netty, Koin |
| Database | PostgreSQL 18 with Exposed and Flyway |
| Reading | Tesseract inside of the process (JavaCPP), PDFBox for PDFs; Claude when a key is set |
| Contract | OpenAPI 3.1 |
| Matching, forecast, receipt fields, rules | No library: they are in here |

## Quick start

A JDK 25 is all it needs, on Windows, Linux or a Mac. Gradle comes with the repository and fetches the rest, PostgreSQL too.

```bash
git clone https://github.com/vaseem148/expense-management-system-be && cd expense-management-system-be
./gradlew :devdb:run        # PostgreSQL 18 on port 55017, data in .pgdata; leave it open
./gradlew :service:run      # in a second terminal: http://localhost:4017/api/docs
```

The first start writes the demo company in the background, twelve months of it, and answers meanwhile. Then start the [app](https://github.com/vaseem148/expense-management-system-fe) and come in with one click.

```bash
bash scripts/check.sh                              # format, compiler, all tests, contract: what GitHub runs
bash scripts/smoke.sh http://localhost:4017        # a visitor gets in and a receipt is read
```

[`.env.example`](.env.example) explains every setting; for local work none has to be set. Your own company in place of the demo: `DEMO=false`, `FIRST_ADMIN_EMAIL` and
`FIRST_ADMIN_PASSWORD`, and a database of its own.

**Claude in place of our own reader:** `ANTHROPIC_API_KEY`. Then the pictures go to Anthropic and every receipt costs a little; `CLAUDE_DAILY_READS` (50) is the limit of a day, and after it, or when Claude
does not answer, our own reader goes on. The demo does not use it.

## The demo company

**Seventh Dune Consulting:** forty people in six departments and twelve months behind them, with receipts that can be opened, claims, card payments, budgets, payments and tax quarters. Nobody has typed it in: one pure function
([`Story`](core/src/main/kotlin/masroof/core/demo/Story.kt)) makes it from a number, a first day and a moment. So time goes on there: every few minutes somebody pays, photographs, hands in, asks or approves, and a server that has
slept for four days writes those four days when it wakes. Every step of the story is taken by the same rules, the same matching and the same way of a claim that everybody else has to use.

**A visitor chooses a door** (employee, manager, finance, administrator) and gets a small world with a few colleagues ([`SmallWorld`](core/src/main/kotlin/masroof/core/demo/SmallWorld.kt)), in which every page has something to do from the first
moment on. The colleagues answer by themselves: a claim that is handed in is decided after half a minute, on the way that everybody has to take. Who only looks sees life as well ([`VisitorLife`](service/src/main/kotlin/masroof/service/demo/VisitorLife.kt)): after a minute the own card is used somewhere,
then colleagues hand something in and decide what has waited longest, and the bank pays. What a visitor does there, nobody else sees, and after two days all of it is deleted. The big company around it can be looked at and not be changed: it answers `demo_shared`.

## Reading

Our own reader works inside of the server, without a key, a service or a network:

1. **A photo becomes a scan** ([`Scan`](service/src/main/kotlin/masroof/service/reading/Scan.kt)): only the paper, straight, black on white whatever the light was. A PDF needs none of this, its text is taken as it is.
2. **Tesseract finds the words**, in English first and in Arabic where something else stands.
3. **Words become fields** ([`ReceiptReader`](core/src/main/kotlin/masroof/core/receipt/ReceiptReader.kt)): the shop, the day, the total among all the other numbers, the VAT, the tax number, what was bought, and what kind of expense it probably is.
4. **Sure is only what something else confirms.** Whoever takes an 8 for a 6 gets the words right, but then the sums do not fit any more. So a total is sure when the rest of the receipt adds up to it; what is not sure is marked in the form, and a person looks at it.
   A wrong value that says it is sure is the worst mistake that a reader can make.

The eight samples of the demo (six pictures, one of them in Arabic, and two PDFs) are drawn and then really read, in about two seconds for a picture on a laptop. Shop, day, total, VAT and tax number are right in all of them; in one line the recogniser wrote "8@ g" for "80 g".

With a key Claude reads in its place. An answer sounds sure even when it is wrong, so the same arithmetic judges it ([`AnswerCheck`](core/src/main/kotlin/masroof/core/receipt/AnswerCheck.kt)). Whatever goes wrong there, our own reader takes over for that receipt, and the
receipt says who has read it.

## Rules

Nine rules, with settings that an administrator can change ([`RuleBook`](core/src/main/kotlin/masroof/core/rule/RuleBook.kt)). The same function answers while somebody types, when a claim is handed in and when it is decided. Each finding carries its numbers, from
which the app makes one sentence, and says whether it **stops**, **warns** (then one sentence of explanation is needed) or only **informs**.

| Rule | For example |
| --- | --- |
| A limit per night, person, day or purchase, by grade | a hotel for 940 dirhams a night, 800 are the limit |
| A receipt is needed above 50 dirhams | |
| Not paid by the company | fines |
| Weekend or public holiday | a dinner on a Sunday; with the holidays of the UAE, by name |
| Too old | 61 days |
| The same receipt twice | the same file, the same picture in another size, the same invoice number, the same purchase |
| Paid by the company card already | claimed as own money on top |
| One bill in two parts | each under the limit, together above it |
| Far above what is usual | 3.1 times the median of this person, or of the company when there are too few |

What must **not** be found is tested as much as what must: the daily karak, the same taxi twice on one day, a subscription every month.

## Claims and money

Expenses are collected in a claim, and a claim has one way ([`ClaimFlow`](core/src/main/kotlin/masroof/core/claim/ClaimFlow.kt)): draft, submitted, approved by the manager, above 5,000 dirhams also by finance, in a payment, paid. It can come back with a
question, be withdrawn or be rejected with a reason. A claim that was paid with a company card from beginning to end is closed when it is approved: there is nothing to pay back.

- **Nobody decides about themselves**, whatever their role, and nobody takes both steps of an approval. The program refuses it and the table does too.
- **Clean claims can be approved together**: those about which no rule has more to say than a remark.
- **A payment** collects approved claims, keeps back what people owe for private use of a card, and becomes a file for the bank. The file cannot be made to run anything in Excel, whatever somebody calls a claim.

## Cards

The bank reports a payment, somebody photographs a bill. Which belongs to which?

- **A pair begins with 100 points** and loses some for everything that does not fit: the amount (a tip, the exchange rate of the bank), the days between, the name ("MARINA GRID HTL DXB" is the Marina Grid Hotel).
- **All open payments of a person are assigned at once** ([`Matching`](core/src/main/kotlin/masroof/core/match/Matching.kt), the Hungarian algorithm): the best receipt for one payment may be the only one for another.
- **Only what is sure is put together by itself:** it fits very well, no other solution comes close, and the expense says that the company's card paid it. The rest are suggestions, each with its points and its reasons. A daily karak at
  the same shop for the same price is a question, not a guess.
- **A person has the last word.** What somebody took apart or refused never comes back, and the assignment is made as if that pair did not exist.
- Everything is looked at again when a payment comes in and when an expense is made, changed or deleted, in the same transaction.

"This was private" turns a payment into a debt, which is kept back from the next payment to that person. If they transfer it, finance says so. Nobody settles their own debt.

## Budgets

A department has a budget for a month; what counts is what was paid with its cards and what its people have handed in: **spent** when it is approved, **committed** while it waits.

**Where will the month end?** Not where the line of today points to: a flight on the second does not mean fifteen flights. The rest of this month is what the rest of the past months was, counted from the same day on, and the range comes from
how far these rests lay apart. "What was known on that day" is taken literally: own money counts from the day on which it was handed in and a card payment from the day on which the bank reported it, so the past is tested without knowledge
of the future. The page says how that went: of so many past months, so many ended inside of their range.

## VAT

For each expense the server asks what an accountant asks, in the same order ([`Vat`](core/src/main/kotlin/masroof/core/vat/Vat.kt)): is there VAT of the UAE on it at all, does the law keep it anyway, is the receipt good enough as evidence, was it for the business? The answer is one
of five (`recoverable`, `blocked`, `evidence_missing`, `no_vat`, `review`) and names its reasons, each with the article of the Decree-Law or its Executive Regulation, and whether it is the **law** or **our own reading** of it.

- Lunch with a client: 5 % on the receipt, nothing back (Reg. 53(1)(a)).
- A hotel in Dubai with a tax invoice: back. Without a tax number on it: nothing until the hotel sends a better one.
- Fuel and phones: a person decides, with a sentence. Against the law or against missing evidence nobody can decide, whoever signs.

A quarter adds up what is approved, line by line, and goes to Excel as a file. The sums are always the sums of the lines.

**This is no tax advice.** The articles were read in the published texts and compared one by one, but by us and not by an adviser.

## Measurements

On a laptop that had other work to do, with PostgreSQL on the same computer and Java with the 256 MB that it gets in the image:

| | |
| --- | --- |
| The demo company from nothing: 4,183 expenses, 928 claims, 1,245 card payments, 27,000 rows in all | complete 21 seconds after the start; the server answers meanwhile |
| Memory after that | 250 MB for the whole process, 57 MB of the heap in use; the database has 28 MB |
| A server that was asleep for nine days | has written them after 1.8 seconds |
| A visitor's own world | 0.15 seconds |
| Start page, claims (employee) and inbox (manager) | 16, 10 and 15 ms |
| VAT quarter with 412 lines, 1,257 card payments, budgets of six departments with their forecasts (finance) | 35, 63 and 98 ms |
| The same page again when nothing is new | 5 to 15 ms |

The times of pages are the middle of 20 requests.

An open page asks every few seconds whether something is new. The answer is nearly always no, and the server knows it without working: PostgreSQL says with one number (`pg_current_snapshot`) whether anybody has written anything since.

## Security

- **Sessions** are rows. The access token (15 minutes, in memory only) names one, and every request looks it up: whoever is switched off or loses a role notices it at the next request. The refresh token is an `HttpOnly`, `SameSite=Strict` cookie and changes with
  every use; an old one that comes back later was stolen and ends the session.
- **Passwords:** Argon2id, one at a time, because each takes 19 MB and the server has 512. An unknown address takes as long as a wrong password.
- **What is not yours does not exist:** 404, not 403. Who sees what is written once ([`Sight`](service/src/main/kotlin/masroof/service/expense/Sight.kt), [`CardSight`](service/src/main/kotlin/masroof/service/card/CardSight.kt)) and is a condition of every query.
- **Every request is checked against the contract:** unknown fields, wrong types and too much of anything are refused before any code sees them.
- **The same key, one effect:** a POST that decides or pays carries an `Idempotency-Key`; the answer is stored in the same transaction as the effect, so a lost answer can be asked for again without paying twice.
- **Files** are what their first bytes say, not what their name says. Pictures lose place, time and camera before they are stored.
- **Limits** for each person and each address: attempts to sign in and new visitors are counted in the database, everything else in memory.
- **Logs** hold ids and codes, never names, amounts or what somebody searched for.

## Tests

More than 350, all of them run by `./gradlew test`.

- **The engine** ([`core`](core/src/test)) is tested with examples from the rules, and with random worlds where an example proves little: every assignment up to 6 x 7 against the best one, every action on a claim in every state by everybody, ten thousand made-up companies
  for the forecast.
- **The service** is tested over HTTP with a real PostgreSQL 18 that the tests start themselves; each spec has a database of its own and a clock that it can turn. Tests with two people at the same moment run in many rounds.
- **The contract is checked in passing:** whatever a test asks, the answer goes through a general validator that knows only [`openapi.yaml`](service/src/main/resources/openapi/openapi.yaml). An answer that differs fails the test, whatever it was looking for.

## Deploy

[`render.yaml`](render.yaml) is a blueprint for [Render](https://render.com) (free, Frankfurt) with a database at [Neon](https://neon.tech) (free).

1. Neon: a project in Frankfurt with PostgreSQL 18; copy the direct address, not the pooled one.
2. Render: *New*, *Blueprint*, this repository. It asks for `DATABASE_URL` (from step 1) and `WEB_ORIGINS` (the address of the app).
3. `bash scripts/smoke.sh https://<name>.onrender.com`: a visitor gets in and a receipt is read.

The [Dockerfile](Dockerfile) makes an image without root rights that brings its tables up to date when it starts. The [pipeline](.github/workflows/ci.yml) starts this image with 512 MB, as much as the free server has, and lets it read a receipt.
The free server sleeps after 15 minutes and needs about a minute to wake; the app says so.

## Limits

- **Left out:** mileage and daily allowances, somebody who approves for somebody else, reminders by mail and push messages, import of a bank file, export to a ledger, exchange gains, projects beside departments, several companies in one installation, a
  live connection (an open page asks every few seconds instead).
- **The card payments come from the simulation.** A bank would call [`CardFeed.record`](service/src/main/kotlin/masroof/service/card/CardFeed.kt), which knows what it has seen before.
- **Exchange rates are made up**, one table for each day. A real company needs those of its bank.
- **VAT:** no reverse charge for services from abroad and no electronic invoices (see the head of [`Vat.kt`](core/src/main/kotlin/masroof/core/vat/Vat.kt)).
- **One server.** Nothing would be wrong with two, but receipts are read one at a time and the limits against rushes are counted in the memory of each.
- Backups, alerting and tracing would come next.

[MIT](LICENSE). The models of Tesseract are Apache 2.0.
