-- What a claim is worth, and how many findings it has, is added up for each claim by itself. The first version of this view grouped all
-- expenses of all claims before anybody could ask about one of them: every number on the start page and in the inbox paid for that.
create or replace view claim_sum as
select
    c.id as claim_id,
    s.lines,
    s.total_fils,
    s.payable_fils,
    s.stops,
    s.warns,
    s.informs
from claim c
left join lateral (
    select
        count(*)::int as lines,
        coalesce(sum(e.amount_fils), 0)::bigint as total_fils,
        coalesce(sum(e.amount_fils) filter (where e.paid_with = 'own_money'), 0)::bigint as payable_fils,
        coalesce(sum(f.stops), 0)::int as stops,
        coalesce(sum(f.warns), 0)::int as warns,
        coalesce(sum(f.informs), 0)::int as informs
    from expense e
    left join lateral (
        select
            count(*) filter (where severity = 'stop') as stops,
            count(*) filter (where severity = 'warn') as warns,
            count(*) filter (where severity = 'inform') as informs
        from finding where finding.expense_id = e.id
    ) f on true
    where e.claim_id = c.id
) s on true;
