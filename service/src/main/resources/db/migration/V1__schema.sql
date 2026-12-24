-- Masroof: the whole schema.
--
-- Money is bigint and never a fraction: *_fils is AED in fils, *_minor is the smallest unit of the currency beside it.
-- A day is a date (a day in Dubai), a moment is timestamptz. Numbers and texts have the same limits as in openapi.yaml.
--
-- world_id says whose a row is. The company itself is the world 01a2a7ec-2200-7000-8000-000000000001; every visitor of the demo gets a
-- world of its own. A person sees the rows of the company and of the own world, and changes only rows of the own world. The foreign
-- keys over (…, world_id) and (…, owner_id) make it impossible to connect things of two worlds or of two people.

create table world (
    id uuid primary key,
    kind text not null check (kind in ('company', 'visitor')),
    created_at timestamptz not null default now(),
    ends_at timestamptz,
    check ((kind = 'visitor') = (ends_at is not null))
);
create unique index world_company on world (kind) where kind = 'company';
create index world_end on world (ends_at) where ends_at is not null;

-- ---------------------------------------------------------------- company and people

create table company (
    id smallint primary key default 1 check (id = 1),
    name text not null check (char_length(name) between 2 and 120),
    name_ar text not null check (char_length(name_ar) between 2 and 120),
    trn text not null check (trn ~ '^[0-9]{15}$'),
    -- above this sum a claim needs finance after the manager
    finance_above_fils bigint not null check (finance_above_fils between 0 and 10000000000)
);

create table department (
    id uuid primary key,
    code text not null unique check (code ~ '^[A-Z]{3}$'),
    name text not null check (char_length(name) between 2 and 80),
    name_ar text not null check (char_length(name_ar) between 2 and 80),
    position smallint not null
);

create table person (
    id uuid primary key,
    world_id uuid not null references world,
    email text not null check (email = lower(email) and char_length(email) between 5 and 160),
    name text not null check (char_length(name) between 1 and 200),
    name_ar text not null check (char_length(name_ar) between 1 and 200),
    job_title text not null check (char_length(job_title) between 1 and 200),
    job_title_ar text not null check (char_length(job_title_ar) between 1 and 200),
    role text not null check (role in ('employee', 'manager', 'finance', 'admin')),
    grade text not null check (grade in ('associate', 'consultant', 'principal', 'partner')),
    department_id uuid not null references department,
    -- whoever is the manager at the moment of the decision decides; null: claims go straight to finance
    manager_id uuid check (manager_id <> id),
    iban text check (iban ~ '^AE[0-9]{21}$'),
    -- argon2id in PHC format; null: cannot sign in with a password (everybody in the demo)
    password_hash text check (char_length(password_hash) <= 300),
    active boolean not null default true,
    version integer not null default 1 check (version > 0),
    created_at timestamptz not null default now(),
    unique (id, world_id),
    unique (world_id, email),
    foreign key (manager_id, world_id) references person (id, world_id)
);
create index person_manager on person (manager_id) where manager_id is not null;
create index person_department on person (department_id, world_id);

create table session (
    id uuid primary key,
    person_id uuid not null references person on delete cascade,
    client text not null check (client in ('web', 'native')),
    created_at timestamptz not null,
    last_used_at timestamptz not null,
    expires_at timestamptz not null,
    revoked_at timestamptz
);
create index session_person on session (person_id) where revoked_at is null;
create index session_end on session (expires_at);

-- Every refresh marks the token it used and adds a new one. A token used less than 30 seconds ago still works, so two tabs that
-- reload together both stay signed in. One that comes back later was stolen: its session ends.
create table refresh_token (
    hash bytea primary key check (octet_length(hash) = 32),
    session_id uuid not null references session on delete cascade,
    created_at timestamptz not null,
    used_at timestamptz
);
create index refresh_token_session on refresh_token (session_id);

-- Counted before the work that it protects. One row per key and window: 'sign_in:<address>', 'upload:<person>', 'claude' (window: the day) ...
create table rate_window (
    key text not null check (char_length(key) <= 200),
    starts_at timestamptz not null,
    hits integer not null check (hits > 0),
    primary key (key, starts_at)
);
create index rate_window_age on rate_window (starts_at);

-- The answer is stored in the same transaction as the effect. The same key again gets the same answer.
create table idempotent_request (
    person_id uuid not null references person on delete cascade,
    key uuid not null,
    request_hash bytea not null check (octet_length(request_hash) = 32),
    status smallint check (status between 200 and 599),
    response text,
    created_at timestamptz not null default now(),
    primary key (person_id, key)
);
create index idempotent_request_age on idempotent_request (created_at);

-- ---------------------------------------------------------------- what expenses are about

create table category (
    id uuid primary key,
    code text not null unique check (code ~ '^[a-z][a-z_]{1,39}$'),
    name text not null check (char_length(name) between 2 and 60),
    name_ar text not null check (char_length(name_ar) between 2 and 60),
    unit text not null check (unit in ('none', 'person', 'night')),
    position smallint not null
);

-- The rules of the company; a visitor who changes one gets a copy in the own world, which wins there.
create table rule (
    code text not null check (code in ('over_limit', 'receipt_missing', 'category_blocked', 'closed_day', 'too_old', 'duplicate_receipt', 'paid_by_card', 'split_purchase', 'unusual_amount')),
    world_id uuid not null references world,
    active boolean not null,
    severity text not null check (severity in ('stop', 'warn', 'inform')),
    settings jsonb not null,
    version integer not null default 1 check (version > 0),
    updated_at timestamptz not null default now(),
    updated_by uuid,
    primary key (code, world_id),
    foreign key (updated_by, world_id) references person (id, world_id)
);

-- Company first, then the copy of a visitor, like the rules.
create table budget (
    department_id uuid not null references department,
    month date not null check (extract(day from month) = 1),
    world_id uuid not null references world,
    amount_fils bigint not null check (amount_fils between 0 and 10000000000),
    version integer not null default 1 check (version > 0),
    primary key (department_id, month, world_id)
);

-- ---------------------------------------------------------------- claims

create table claim (
    id uuid primary key,
    world_id uuid not null,
    owner_id uuid not null,
    -- given when it is submitted for the first time
    number text unique check (number ~ '^C-20[0-9]{2}-[0-9]{5}$'),
    title text not null check (char_length(title) between 1 and 120),
    state text not null default 'draft' check (state in ('draft', 'submitted', 'finance_review', 'changes_requested', 'approved', 'in_payment', 'paid', 'closed', 'rejected')),
    -- nobody decides the own claim, and nobody takes both steps
    manager_by uuid references person check (manager_by <> owner_id),
    manager_at timestamptz,
    finance_by uuid references person check (finance_by <> owner_id and finance_by <> manager_by),
    finance_at timestamptz,
    submitted_at timestamptz,
    decided_at timestamptz,
    version integer not null default 1 check (version > 0),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (id, owner_id),
    unique (id, world_id),
    foreign key (owner_id, world_id) references person (id, world_id),
    check (state = 'draft' or (number is not null and submitted_at is not null)),
    check (state not in ('approved', 'in_payment', 'paid', 'closed', 'rejected') or decided_at is not null),
    -- approved means that somebody approved it
    check (state not in ('approved', 'in_payment', 'paid', 'closed') or manager_by is not null or finance_by is not null),
    check ((manager_by is null) = (manager_at is null) and (finance_by is null) = (finance_at is null))
);
create index claim_owner on claim (owner_id, created_at desc);
create index claim_waiting on claim (world_id, state, submitted_at) where state in ('submitted', 'finance_review');
create index claim_list on claim (world_id, created_at desc);

create table claim_event (
    id uuid primary key default uuidv7(),
    claim_id uuid not null references claim on delete cascade,
    kind text not null check (kind in ('created', 'submitted', 'withdrawn', 'manager_approved', 'finance_approved', 'changes_requested', 'rejected', 'commented', 'in_payment', 'payment_cancelled', 'paid', 'closed')),
    -- null: the program itself
    by_id uuid references person,
    text text not null default '' check (char_length(text) <= 1000),
    at timestamptz not null
);
create index claim_event_claim on claim_event (claim_id, at, id);

-- ---------------------------------------------------------------- expenses

create table expense (
    id uuid primary key,
    world_id uuid not null,
    owner_id uuid not null,
    claim_id uuid,
    -- the department of the owner on the day it was saved: a move to another one does not change last month
    department_id uuid not null references department,
    category_id uuid references category,
    merchant text not null check (char_length(merchant) <= 120),
    -- the merchant as the program compares it (core), without case, accents, legal forms and branch numbers
    merchant_key text not null check (char_length(merchant_key) <= 120),
    spent_on date not null check (spent_on between '2015-01-01' and '2100-12-31'),
    purpose text not null check (char_length(purpose) <= 300),
    attendees text not null check (char_length(attendees) <= 300),
    justification text not null check (char_length(justification) <= 500),
    units smallint not null check (units between 1 and 500),
    paid_with text not null check (paid_with in ('own_money', 'company_card')),
    paid_in_cash boolean not null check (not (paid_in_cash and paid_with = 'company_card')),

    currency text not null check (currency ~ '^[A-Z]{3}$'),
    amount_minor bigint not null check (amount_minor between 1 and 1000000000000),
    -- dirhams for one unit times 1,000,000 on rate_day; fixed when the expense is saved
    rate_micro bigint not null check (rate_micro between 1 and 1000000000000),
    rate_day date not null,
    amount_fils bigint not null check (amount_fils between 1 and 100000000),
    check (currency <> 'AED' or (amount_fils = amount_minor and rate_micro = 1000000)),

    -- what the receipt says
    invoice_kind text not null check (invoice_kind in ('none', 'simplified', 'full')),
    invoice_number text not null check (char_length(invoice_number) <= 60),
    invoice_trn text not null check (char_length(invoice_trn) <= 20),
    invoice_vat_minor bigint check (invoice_vat_minor between 0 and amount_minor),
    -- what follows from it, and what finance decided
    vat_status text not null check (vat_status in ('recoverable', 'blocked', 'evidence_missing', 'no_vat', 'review')),
    vat_fils bigint not null check (vat_fils between 0 and amount_fils),
    reclaimed_fils bigint not null check (reclaimed_fils between 0 and vat_fils),
    vat_reasons jsonb not null,
    vat_decision text check (vat_decision in ('reclaim', 'refuse')),
    vat_note text check (char_length(vat_note) <= 300),
    vat_by uuid references person,
    vat_at timestamptz,
    check (vat_status = 'recoverable' or reclaimed_fils = 0),
    check (num_nonnulls(vat_decision, vat_note, vat_by, vat_at) in (0, 4)),

    version integer not null default 1 check (version > 0),
    captured_at timestamptz not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (id, owner_id),
    foreign key (owner_id, world_id) references person (id, world_id),
    -- a claim holds expenses of its owner only
    foreign key (claim_id, owner_id) references claim (id, owner_id)
);
create index expense_owner on expense (owner_id, spent_on desc, id);
create index expense_claim on expense (claim_id) where claim_id is not null;
create index expense_list on expense (world_id, spent_on desc, id);
create index expense_department on expense (department_id, spent_on);
-- history of a merchant (category, usual amount), and the search for the same purchase
create index expense_merchant on expense (merchant_key, spent_on desc) where merchant_key <> '';
create index expense_invoice on expense (invoice_trn, invoice_number) where invoice_number <> '';

-- What the rules said when the expense was last checked: on every save, on submitting and on every decision.
create table finding (
    expense_id uuid not null references expense on delete cascade,
    position smallint not null check (position between 0 and 19),
    code text not null check (code in ('over_limit', 'receipt_missing', 'category_blocked', 'closed_day', 'too_old', 'duplicate_receipt', 'paid_by_card', 'split_purchase', 'unusual_amount', 'incomplete')),
    severity text not null check (severity in ('stop', 'warn', 'inform')),
    -- the "details" of the contract
    details jsonb not null,
    primary key (expense_id, position)
);
create index finding_code on finding (code);

-- ---------------------------------------------------------------- receipts

create table receipt (
    id uuid primary key,
    world_id uuid not null,
    owner_id uuid not null,
    -- one receipt for one expense
    expense_id uuid unique,
    state text not null check (state in ('waiting', 'reading', 'done', 'failed')),
    media_type text not null check (media_type in ('image/jpeg', 'image/png', 'application/pdf')),
    size_bytes integer not null check (size_bytes between 0 and 10485760),
    width integer not null check (width between 1 and 1600),
    height integer not null check (height between 1 and 20000),
    pages smallint not null check (pages between 1 and 5),
    sample text check (char_length(sample) <= 40),
    -- of the file as it was sent, and of the picture (distance: bit_count(a # b)); null for a drawn one
    sha256 bytea check (octet_length(sha256) = 32),
    picture_hash bit varying(1024),
    -- a receipt of the demo history has no file: it is drawn from this whenever somebody looks at it
    drawing jsonb,
    file_key text check (char_length(file_key) <= 200),
    -- the "reading" of the contract, null until the state is done
    reading jsonb,
    -- The receipt is its own place in the queue. A reading whose server died is taken again after lease_until.
    queued_at timestamptz,
    attempts smallint not null default 0 check (attempts between 0 and 20),
    lease_until timestamptz,
    captured_at timestamptz not null,
    created_at timestamptz not null,
    foreign key (owner_id, world_id) references person (id, world_id),
    foreign key (expense_id, owner_id) references expense (id, owner_id),
    check ((drawing is null) = (file_key is not null)),
    check (drawing is not null or sha256 is not null),
    check ((state = 'done') = (reading is not null)),
    check (state not in ('waiting', 'reading') or queued_at is not null),
    check ((state = 'reading') = (lease_until is not null))
);
create index receipt_queue on receipt (queued_at) where state in ('waiting', 'reading');
create index receipt_owner on receipt (owner_id, created_at desc);
create index receipt_sha on receipt (sha256) where sha256 is not null;
create index receipt_picture on receipt (world_id, created_at) where picture_hash is not null;

-- STORAGE=database: for hosts whose disk is emptied with every restart
create table stored_file (
    key text primary key check (char_length(key) between 3 and 200),
    bytes bytea not null check (octet_length(bytes) between 1 and 10485760),
    created_at timestamptz not null default now()
);
-- pictures are compressed already
alter table stored_file alter column bytes set storage external;

-- ---------------------------------------------------------------- company cards

create table card (
    id uuid primary key,
    world_id uuid not null,
    holder_id uuid not null,
    label text not null check (char_length(label) between 2 and 60),
    last4 text not null check (last4 ~ '^[0-9]{4}$'),
    monthly_limit_fils bigint not null check (monthly_limit_fils between 0 and 100000000),
    unique (id, holder_id, world_id),
    foreign key (holder_id, world_id) references person (id, world_id)
);
create index card_holder on card (holder_id);

create table card_transaction (
    id uuid primary key,
    world_id uuid not null,
    card_id uuid not null,
    holder_id uuid not null,
    -- the reference of the bank: the same line again changes nothing
    bank_reference text not null unique check (char_length(bank_reference) between 1 and 80),
    merchant text not null check (char_length(merchant) between 1 and 120),
    merchant_key text not null check (char_length(merchant_key) <= 120),
    country text check (country ~ '^[A-Z]{2}$'),
    happened_on date not null check (happened_on between '2015-01-01' and '2100-12-31'),
    posted_on date check (posted_on >= happened_on),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    amount_minor bigint not null check (amount_minor between 1 and 1000000000000),
    -- what the bank takes in AED, and its fee for a foreign currency
    billed_fils bigint not null check (billed_fils between 1 and 100000000),
    fee_fils bigint not null check (fee_fils between 0 and 10000000),
    state text not null check (state in ('open', 'matched', 'private')),
    -- one payment, one expense, both ways
    expense_id uuid unique,
    match_how text check (match_how in ('by_itself', 'by_person')),
    match_score smallint check (match_score between 0 and 100),
    match_reasons jsonb,
    matched_by uuid references person,
    matched_at timestamptz,
    note text not null default '' check (char_length(note) <= 300),
    version integer not null default 1 check (version > 0),
    created_at timestamptz not null,
    foreign key (card_id, holder_id, world_id) references card (id, holder_id, world_id),
    -- only an expense of the holder can belong to it
    foreign key (expense_id, holder_id) references expense (id, owner_id),
    check ((state = 'matched') = (expense_id is not null)),
    check ((state = 'matched') = (match_how is not null and matched_at is not null and match_reasons is not null)),
    check (match_how is distinct from 'by_person' or matched_by is not null)
);
create index card_transaction_card on card_transaction (card_id, happened_on desc, id);
create index card_transaction_holder on card_transaction (holder_id, happened_on desc, id);
create index card_transaction_list on card_transaction (world_id, happened_on desc, id);
create index card_transaction_open on card_transaction (holder_id) where state = 'open';

-- Candidates for open payments, written new by the matching for one holder at a time. rank 1 is the suggestion.
create table match_candidate (
    transaction_id uuid not null references card_transaction on delete cascade,
    expense_id uuid not null references expense on delete cascade,
    rank smallint not null check (rank between 1 and 5),
    score smallint not null check (score between 0 and 100),
    reasons jsonb not null,
    primary key (transaction_id, rank),
    unique (transaction_id, expense_id)
);
create index match_candidate_expense on match_candidate (expense_id);

-- ---------------------------------------------------------------- paying people back

create table payment_batch (
    id uuid primary key,
    world_id uuid not null references world,
    number text not null unique check (number ~ '^P-20[0-9]{2}-[0-9]{4}$'),
    state text not null check (state in ('ready', 'paid', 'cancelled')),
    created_by uuid not null references person,
    created_at timestamptz not null,
    paid_on date,
    closed_by uuid references person,
    closed_at timestamptz,
    cancel_reason text not null default '' check (char_length(cancel_reason) <= 300),
    version integer not null default 1 check (version > 0),
    unique (id, world_id),
    check ((state = 'paid') = (paid_on is not null)),
    check ((state = 'ready') = (closed_at is null))
);
create index payment_batch_list on payment_batch (world_id, created_at desc);

create table payment_line (
    batch_id uuid not null,
    world_id uuid not null,
    person_id uuid not null,
    -- copied when the batch is made: a later change of the person does not change a file that is at the bank
    payee text not null check (char_length(payee) between 1 and 200),
    iban text not null check (iban ~ '^AE[0-9]{21}$'),
    gross_fils bigint not null check (gross_fils between 1 and 10000000000),
    deducted_fils bigint not null check (deducted_fils between 0 and gross_fils),
    primary key (batch_id, person_id),
    foreign key (batch_id, world_id) references payment_batch (id, world_id) on delete cascade,
    foreign key (person_id, world_id) references person (id, world_id)
);

create table payment_claim (
    batch_id uuid not null,
    -- the owner of the claim and the person of the line are the same
    person_id uuid not null,
    claim_id uuid not null,
    amount_fils bigint not null check (amount_fils between 1 and 10000000000),
    -- false after the batch was cancelled
    live boolean not null default true,
    primary key (batch_id, claim_id),
    foreign key (batch_id, person_id) references payment_line (batch_id, person_id) on delete cascade,
    foreign key (claim_id, person_id) references claim (id, owner_id)
);
-- a claim is in one live batch at a time, whatever two people press at the same moment
create unique index payment_claim_live on payment_claim (claim_id) where live;

-- Private spending on a company card: money that the person owes the company.
create table repayment (
    id uuid primary key,
    world_id uuid not null,
    person_id uuid not null,
    transaction_id uuid not null unique references card_transaction,
    amount_fils bigint not null check (amount_fils between 1 and 110000000),
    -- how it was settled at last: null while something is open
    settled text check (settled in ('deducted', 'transferred', 'waived')),
    note text not null default '' check (char_length(note) <= 300),
    version integer not null default 1 check (version > 0),
    created_at timestamptz not null,
    unique (id, person_id),
    foreign key (person_id, world_id) references person (id, world_id)
);
create index repayment_person on repayment (person_id) where settled is null;

-- Parts of a repayment: kept back from a payment (batch_id), paid by the person, or let go. The parts never pass the amount: the
-- program locks the repayment before it adds one, and repayment_open below is the only place that computes the rest.
create table repayment_part (
    id uuid primary key default uuidv7(),
    repayment_id uuid not null,
    person_id uuid not null,
    batch_id uuid,
    amount_fils bigint not null check (amount_fils between 1 and 110000000),
    -- false after the batch was cancelled
    live boolean not null default true,
    by_id uuid not null references person,
    at timestamptz not null,
    foreign key (repayment_id, person_id) references repayment (id, person_id) on delete cascade,
    foreign key (batch_id, person_id) references payment_line (batch_id, person_id)
);
create index repayment_part_repayment on repayment_part (repayment_id) where live;
create index repayment_part_batch on repayment_part (batch_id) where batch_id is not null;

-- ---------------------------------------------------------------- program

create table activity (
    id uuid primary key default uuidv7(),
    world_id uuid not null references world,
    kind text not null check (kind in ('expense_created', 'claim_submitted', 'claim_withdrawn', 'claim_approved', 'claim_sent_back', 'claim_rejected', 'claim_commented', 'payment_created', 'payment_paid', 'payment_cancelled', 'card_paid', 'card_matched', 'card_unmatched', 'card_private', 'repayment_settled', 'vat_decided', 'budget_changed', 'rule_changed', 'person_created', 'person_changed')),
    at timestamptz not null,
    -- null: the program itself
    by_id uuid references person,
    -- whose thing it is: an employee sees only what is about the own things
    owner_id uuid references person,
    about text not null check (char_length(about) <= 200),
    link_kind text check (link_kind in ('expense', 'claim', 'payment', 'transaction', 'department', 'person', 'rule')),
    link_id text check (char_length(link_id) <= 40),
    amount_fils bigint,
    check ((link_kind is null) = (link_id is null))
);
create index activity_list on activity (world_id, at desc, id);
create index activity_owner on activity (owner_id, at desc) where owner_id is not null;

create table job (
    id bigint generated always as identity primary key,
    kind text not null check (char_length(kind) <= 40),
    payload jsonb not null default '{}',
    state text not null default 'waiting' check (state in ('waiting', 'running', 'failed')),
    run_at timestamptz not null default now(),
    attempts smallint not null default 0,
    max_attempts smallint not null default 3 check (max_attempts between 1 and 10),
    -- a job whose worker died is taken again after this moment
    lease_until timestamptz,
    dedupe_key text check (char_length(dedupe_key) <= 160),
    last_error text check (char_length(last_error) <= 500),
    created_at timestamptz not null default now(),
    check ((state = 'running') = (lease_until is not null))
);
create index job_next on job (run_at, id) where state = 'waiting';
create index job_lease on job (lease_until) where state = 'running';
-- the same work waits once
create unique index job_dedupe on job (dedupe_key) where state = 'waiting' and dedupe_key is not null;

create table number_counter (
    kind text not null check (kind in ('claim', 'payment')),
    year smallint not null,
    last integer not null check (last between 1 and 99999),
    primary key (kind, year)
);

-- How far the demo company has been written. The story is made again when its version changes or when it no longer reaches yesterday.
create table demo_state (
    id smallint primary key default 1 check (id = 1),
    story integer not null,
    seed bigint not null,
    first_day date not null,
    -- null: the seed was interrupted and is made again from the start
    finished_at timestamptz,
    -- everything up to this moment has happened
    lived_until timestamptz not null
);

-- ---------------------------------------------------------------- one definition for numbers that many places show

-- The sums of a claim.
create view claim_sum as
select
    c.id as claim_id,
    count(e.id)::int as lines,
    coalesce(sum(e.amount_fils), 0)::bigint as total_fils,
    coalesce(sum(e.amount_fils) filter (where e.paid_with = 'own_money'), 0)::bigint as payable_fils,
    coalesce(sum(f.stops), 0)::int as stops,
    coalesce(sum(f.warns), 0)::int as warns,
    coalesce(sum(f.informs), 0)::int as informs
from claim c
left join expense e on e.claim_id = c.id
left join lateral (
    select
        count(*) filter (where severity = 'stop') as stops,
        count(*) filter (where severity = 'warn') as warns,
        count(*) filter (where severity = 'inform') as informs
    from finding where finding.expense_id = e.id
) f on true
group by c.id;

-- What the company has spent, line by line; budgets, the home page and the forecast read only this.
-- Own money counts when a claim is submitted (committed) and approved (spent). Card money counts as spent from the day the bank reports it,
-- with its fee, whether or not there is a receipt; the expense that belongs to it is not counted a second time. Private spending does not count.
create view spend as
select
    e.id,
    'expense' as source,
    e.world_id,
    e.owner_id as person_id,
    e.department_id,
    e.category_id,
    e.spent_on as day,
    e.amount_fils,
    case when c.state in ('submitted', 'finance_review') then 'committed' else 'spent' end as stage
from expense e
join claim c on c.id = e.claim_id
where e.paid_with = 'own_money' and c.state in ('submitted', 'finance_review', 'approved', 'in_payment', 'paid', 'closed')
union all
select
    t.id,
    'card',
    t.world_id,
    t.holder_id,
    coalesce(e.department_id, p.department_id),
    e.category_id,
    t.happened_on,
    t.billed_fils + t.fee_fils,
    'spent'
from card_transaction t
join person p on p.id = t.holder_id
left join expense e on e.id = t.expense_id
where t.state <> 'private';

-- What is still owed of every repayment.
create view repayment_open as
select
    r.id as repayment_id,
    r.person_id,
    r.world_id,
    r.amount_fils,
    (r.amount_fils - coalesce(sum(p.amount_fils) filter (where p.live), 0))::bigint as open_fils
from repayment r
left join repayment_part p on p.repayment_id = r.id
group by r.id;

-- ---------------------------------------------------------------- the end of a visit

-- Deletes everything of a visitor in the order that the foreign keys allow. The files of the receipts are deleted by the program, before.
create function forget_world(which uuid) returns void language plpgsql as $$
begin
    if exists (select 1 from world where id = which and kind = 'company') then
        raise exception 'the company itself is not forgotten';
    end if;
    delete from activity where world_id = which;
    delete from repayment where world_id = which;
    delete from payment_batch where world_id = which;
    delete from card_transaction where world_id = which;
    delete from card where world_id = which;
    delete from receipt where world_id = which;
    delete from expense where world_id = which;
    delete from claim where world_id = which;
    delete from rule where world_id = which;
    delete from budget where world_id = which;
    delete from person where world_id = which;
    delete from world where id = which;
end;
$$;
