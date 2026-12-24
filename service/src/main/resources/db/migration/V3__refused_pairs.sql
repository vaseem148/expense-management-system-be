-- Pairs of a card payment and an expense that somebody took apart or refused. The program never suggests them again and never pins them by
-- itself. A person can still match them; that forgets the refusal.
create table refused_pair (
    transaction_id uuid not null references card_transaction on delete cascade,
    expense_id uuid not null references expense on delete cascade,
    by_id uuid not null references person,
    at timestamptz not null,
    primary key (transaction_id, expense_id)
);
create index refused_pair_expense on refused_pair (expense_id);
