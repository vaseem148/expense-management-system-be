-- What the program needs to work, with or without the demo: the company, its departments, categories and rules.
-- The ids are those of the examples in openapi.yaml. The people come from the demo (demo/) or from FIRST_ADMIN_EMAIL.

insert into world (id, kind) values ('01a2a7ec-2200-7000-8000-000000000001', 'company');

insert into company (name, name_ar, trn, finance_above_fils)
values ('Seventh Dune Consulting', 'الكثيب السابع للاستشارات', '100482917300003', 500000);

insert into department (id, code, name, name_ar, position) values
    ('01a2a7ec-2200-7000-8000-000000000201', 'STR', 'Strategy', 'الاستراتيجية', 1),
    ('01a2a7ec-2200-7000-8000-000000000202', 'TEC', 'Technology', 'التقنية', 2),
    ('01a2a7ec-2200-7000-8000-000000000203', 'OPS', 'Operations', 'العمليات', 3),
    ('01a2a7ec-2200-7000-8000-000000000204', 'BDV', 'Business Development', 'تطوير الأعمال', 4),
    ('01a2a7ec-2200-7000-8000-000000000205', 'PPL', 'People and Office', 'الموارد البشرية والمكتب', 5),
    ('01a2a7ec-2200-7000-8000-000000000206', 'FIN', 'Finance', 'المالية', 6);

-- How the VAT of a category is judged stands in core (vat), beside the articles.
insert into category (id, code, name, name_ar, unit, position) values
    ('01a2a7ec-2200-7000-8000-000000000301', 'client_meal', 'Meal with clients', 'وجبة مع عملاء', 'person', 1),
    ('01a2a7ec-2200-7000-8000-000000000302', 'travel_meal', 'Meal on a business trip', 'وجبة في رحلة عمل', 'person', 2),
    ('01a2a7ec-2200-7000-8000-000000000303', 'hotel', 'Hotel', 'فندق', 'night', 3),
    ('01a2a7ec-2200-7000-8000-000000000304', 'flight', 'Flight', 'رحلة جوية', 'none', 4),
    ('01a2a7ec-2200-7000-8000-000000000305', 'taxi', 'Taxi and public transport', 'سيارة أجرة ومواصلات', 'none', 5),
    ('01a2a7ec-2200-7000-8000-000000000306', 'fuel_parking', 'Fuel, tolls and parking', 'وقود ورسوم طرق ومواقف', 'none', 6),
    ('01a2a7ec-2200-7000-8000-000000000307', 'software', 'Software and subscriptions', 'برامج واشتراكات', 'none', 7),
    ('01a2a7ec-2200-7000-8000-000000000308', 'office', 'Office supplies', 'لوازم مكتبية', 'none', 8),
    ('01a2a7ec-2200-7000-8000-000000000309', 'equipment', 'Equipment', 'أجهزة ومعدات', 'none', 9),
    ('01a2a7ec-2200-7000-8000-000000000310', 'phone', 'Phone and internet', 'هاتف وإنترنت', 'none', 10),
    ('01a2a7ec-2200-7000-8000-000000000311', 'training', 'Courses and conferences', 'دورات ومؤتمرات', 'none', 11),
    ('01a2a7ec-2200-7000-8000-000000000312', 'team_event', 'Team event and gifts', 'فعالية للفريق وهدايا', 'person', 12),
    ('01a2a7ec-2200-7000-8000-000000000313', 'government_fee', 'Government and visa fees', 'رسوم حكومية وتأشيرات', 'none', 13),
    ('01a2a7ec-2200-7000-8000-000000000314', 'fine', 'Traffic fine', 'مخالفة مرورية', 'none', 14),
    ('01a2a7ec-2200-7000-8000-000000000315', 'other', 'Something else', 'شيء آخر', 'none', 15);

insert into rule (code, world_id, active, severity, settings, updated_at) values
    ('over_limit', '01a2a7ec-2200-7000-8000-000000000001', true, 'warn', '{"limits": [
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000303", "grade": null, "per": "night", "limit": {"amount": 80000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000303", "grade": "principal", "per": "night", "limit": {"amount": 110000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000303", "grade": "partner", "per": "night", "limit": {"amount": 160000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000301", "grade": null, "per": "person", "limit": {"amount": 12000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000302", "grade": null, "per": "day", "limit": {"amount": 20000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000305", "grade": null, "per": "day", "limit": {"amount": 25000, "currency": "AED"}},
        {"categoryId": "01a2a7ec-2200-7000-8000-000000000309", "grade": null, "per": "expense", "limit": {"amount": 600000, "currency": "AED"}}
    ]}', '2025-12-24T05:00:00Z'),
    ('receipt_missing', '01a2a7ec-2200-7000-8000-000000000001', true, 'stop', '{"above": {"amount": 5000, "currency": "AED"}}', '2025-12-24T05:00:00Z'),
    ('category_blocked', '01a2a7ec-2200-7000-8000-000000000001', true, 'stop', '{"categoryIds": ["01a2a7ec-2200-7000-8000-000000000314"]}', '2025-12-24T05:00:00Z'),
    ('closed_day', '01a2a7ec-2200-7000-8000-000000000001', true, 'inform', '{"weekend": true, "holidays": true, "categoryIds": ["01a2a7ec-2200-7000-8000-000000000303", "01a2a7ec-2200-7000-8000-000000000304"]}', '2025-12-24T05:00:00Z'),
    ('too_old', '01a2a7ec-2200-7000-8000-000000000001', true, 'warn', '{"days": 60}', '2025-12-24T05:00:00Z'),
    ('duplicate_receipt', '01a2a7ec-2200-7000-8000-000000000001', true, 'stop', '{"days": 180}', '2025-12-24T05:00:00Z'),
    ('paid_by_card', '01a2a7ec-2200-7000-8000-000000000001', true, 'stop', '{"days": 4}', '2025-12-24T05:00:00Z'),
    ('split_purchase', '01a2a7ec-2200-7000-8000-000000000001', true, 'warn', '{"days": 2}', '2025-12-24T05:00:00Z'),
    ('unusual_amount', '01a2a7ec-2200-7000-8000-000000000001', true, 'inform', '{"strictness": 35, "minCount": 8}', '2025-12-24T05:00:00Z');
