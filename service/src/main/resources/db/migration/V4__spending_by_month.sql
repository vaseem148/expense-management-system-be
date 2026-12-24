-- Two more columns for the budgets: the month of a line, and the day on which the company came to know of it. Own money is known when it is
-- handed in, a card payment when the bank reports it. The forecast is tested with what was known at the time, not with what came later.
create or replace view spend as
select
    e.id,
    'expense' as source,
    e.world_id,
    e.owner_id as person_id,
    e.department_id,
    e.category_id,
    e.spent_on as day,
    e.amount_fils,
    case when c.state in ('submitted', 'finance_review') then 'committed' else 'spent' end as stage,
    date_trunc('month', e.spent_on::timestamp)::date as month,
    (c.submitted_at at time zone 'Asia/Dubai')::date as known_on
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
    'spent',
    date_trunc('month', t.happened_on::timestamp)::date,
    coalesce(t.posted_on, t.happened_on)
from card_transaction t
join person p on p.id = t.holder_id
left join expense e on e.id = t.expense_id
where t.state <> 'private';
